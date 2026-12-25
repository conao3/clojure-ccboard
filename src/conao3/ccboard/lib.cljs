(ns conao3.ccboard.lib
  (:require
   [clojure.string :as str]
   [conao3.ccboard.schema :as c.schema]
   [conao3.ccboard.util :as c.util]
   [goog.object :as gobj]
   [schema.core :as s]))

(when goog.DEBUG
  (s/set-fn-validation! true))

(s/defn ^:private parse-structured-patch-hunk :- c.schema/StructuredPatchHunk
  [hunk :- s/Any]
  {:oldStart (:oldStart hunk)
   :oldLines (:oldLines hunk)
   :newStart (:newStart hunk)
   :newLines (:newLines hunk)
   :lines (vec (:lines hunk))})

(defn ^:private string-or-nil [x]
  (when (string? x) x))

(defn ^:private well-formed-hunk? [hunk]
  (and (map? hunk)
       (nil? (s/check c.schema/StructuredPatchHunk
                      (select-keys hunk [:oldStart :oldLines :newStart :newLines :lines])))))

(s/defn ^:private parse-tool-use-result :- (s/maybe c.schema/ToolUseResult)
  [tool-use-result :- s/Any
   stringify-fn :- s/Any]
  (when (map? tool-use-result)
    (let [{:keys [content structuredPatch]} tool-use-result]
      {:type (string-or-nil (:type tool-use-result))
       :filePath (string-or-nil (:filePath tool-use-result))
       :oldString (string-or-nil (:oldString tool-use-result))
       :newString (string-or-nil (:newString tool-use-result))
       :content (when content
                  (if (string? content) content (stringify-fn content)))
       :structuredPatch (when (and (sequential? structuredPatch)
                                   (every? well-formed-hunk? structuredPatch))
                          (mapv parse-structured-patch-hunk structuredPatch))})))

(defn- content-blocks
  "Blocks of a message content, which is a string or a list of blocks."
  [content]
  (cond
    (string? content) [{:type "text" :text content}]
    (sequential? content) (mapv #(if (string? %) {:type "text" :text %} %) content)
    :else []))

(s/defn ^:private parse-user-content-block :- c.schema/UserContentBlock
  [block :- s/Any
   stringify-fn :- s/Any
   tool-use-result :- s/Any]
  {:type (:type block)
   :text (:text block)
   :tool_use_id (:tool_use_id block)
   :content (when-let [c (:content block)]
              (if (string? c) c (stringify-fn c)))
   :toolUseResult (when (= "tool_result" (:type block))
                    (parse-tool-use-result tool-use-result stringify-fn))})

(s/defn ^:private parse-user-content :- [c.schema/UserContentBlock]
  [content :- s/Any
   stringify-fn :- s/Any
   tool-use-result :- s/Any]
  (mapv #(parse-user-content-block % stringify-fn tool-use-result) (content-blocks content)))

(s/defn parse-user-message :- c.schema/UserMessage
  [data :- s/Any
   project-id :- c.schema/ProjectId
   session-id :- c.schema/SessionId
   message-id :- c.schema/MessageId
   idx :- s/Int
   line :- s/Str
   stringify-fn :- s/Any]
  {:typename "UserMessage"
   :id (c.util/encode-id "Message" (str project-id "/" session-id "/" idx))
   :project-id project-id
   :session-id session-id
   :message-id message-id
   :raw-message line
   :parent-uuid (:parentUuid data)
   :is-sidechain (boolean (:isSidechain data))
   :user-type (:userType data)
   :cwd (:cwd data)
   :version (:version data)
   :git-branch (:gitBranch data)
   :timestamp (:timestamp data)
   :message {:role (get-in data [:message :role])
             :content (parse-user-content (get-in data [:message :content]) stringify-fn (:toolUseResult data))}
   :thinking-metadata (when-let [tm (:thinkingMetadata data)]
                       {:level (:level tm)
                        :disabled (boolean (:disabled tm))
                        :triggers (or (:triggers tm) [])})})

(s/defn ^:private parse-assistant-content-block :- c.schema/AssistantContentBlock
  [block :- s/Any
   stringify-fn :- s/Any]
  {:type (:type block)
   :text (:text block)
   :thinking (:thinking block)
   :signature (:signature block)
   :id (:id block)
   :name (:name block)
   :input (when-let [input (:input block)] (stringify-fn input))
   :tool_use_id (:tool_use_id block)
   :content (when-let [content (:content block)]
              (if (string? content) content (stringify-fn content)))})

(s/defn parse-assistant-message :- c.schema/AssistantMessage
  [data :- s/Any
   project-id :- c.schema/ProjectId
   session-id :- c.schema/SessionId
   message-id :- c.schema/MessageId
   idx :- s/Int
   line :- s/Str
   stringify-fn :- s/Any]
  (let [msg (:message data)
        usage (:usage msg)
        cache-creation (:cache_creation usage)]
    {:typename "AssistantMessage"
     :id (c.util/encode-id "Message" (str project-id "/" session-id "/" idx))
     :project-id project-id
     :session-id session-id
     :message-id message-id
     :raw-message line
     :parent-uuid (:parentUuid data)
     :is-sidechain (boolean (:isSidechain data))
     :user-type (:userType data)
     :cwd (:cwd data)
     :version (:version data)
     :git-branch (:gitBranch data)
     :request-id (:requestId data)
     :timestamp (:timestamp data)
     :message {:model (:model msg)
               :message-id (:id msg)
               :type (:type msg)
               :role (:role msg)
               :content (mapv #(parse-assistant-content-block % stringify-fn) (content-blocks (:content msg)))
               :stop_reason (:stop_reason msg)
               :stop_sequence (:stop_sequence msg)
               :usage {:input_tokens (:input_tokens usage)
                       :cache_creation_input_tokens (:cache_creation_input_tokens usage)
                       :cache_read_input_tokens (:cache_read_input_tokens usage)
                       :cache_creation (when cache-creation
                                         {:ephemeral_5m_input_tokens (:ephemeral_5m_input_tokens cache-creation)
                                          :ephemeral_1h_input_tokens (:ephemeral_1h_input_tokens cache-creation)})
                       :output_tokens (:output_tokens usage)
                       :service_tier (:service_tier usage)}}}))

(s/defn parse-file-history-snapshot-message :- c.schema/FileHistorySnapshotMessage
  [data :- s/Any
   project-id :- c.schema/ProjectId
   session-id :- c.schema/SessionId
   message-id :- c.schema/MessageId
   idx :- s/Int
   line :- s/Str
   stringify-fn :- s/Any]
  (let [snapshot (:snapshot data)]
    {:typename "FileHistorySnapshotMessage"
     :id (c.util/encode-id "Message" (str project-id "/" session-id "/" idx))
     :project-id project-id
     :session-id session-id
     :message-id message-id
     :raw-message line
     :snapshot {:message-id (:messageId snapshot)
                :tracked-file-backups (some-> (:trackedFileBackups snapshot) stringify-fn)
                :timestamp (:timestamp snapshot)}
     :is-snapshot-update (boolean (:isSnapshotUpdate data))}))

(s/defn parse-queue-operation-message :- c.schema/QueueOperationMessage
  [data :- s/Any
   project-id :- c.schema/ProjectId
   session-id :- c.schema/SessionId
   message-id :- c.schema/MessageId
   idx :- s/Int
   line :- s/Str]
  {:typename "QueueOperationMessage"
   :id (c.util/encode-id "Message" (str project-id "/" session-id "/" idx))
   :project-id project-id
   :session-id session-id
   :message-id message-id
   :raw-message line
   :operation (:operation data)
   :timestamp (:timestamp data)
   :content (:content data)
   :queue-session-id (:sessionId data)})

(s/defn parse-system-message :- c.schema/SystemMessage
  [data :- s/Any
   project-id :- c.schema/ProjectId
   session-id :- c.schema/SessionId
   message-id :- c.schema/MessageId
   idx :- s/Int
   line :- s/Str]
  {:typename "SystemMessage"
   :id (c.util/encode-id "Message" (str project-id "/" session-id "/" idx))
   :project-id project-id
   :session-id session-id
   :message-id message-id
   :raw-message line
   :parent-uuid (:parentUuid data)
   :logical-parent-uuid (:logicalParentUuid data)
   :is-sidechain (boolean (:isSidechain data))
   :user-type (:userType data)
   :cwd (:cwd data)
   :version (:version data)
   :git-branch (:gitBranch data)
   :subtype (:subtype data)
   :content (:content data)
   :is-meta (boolean (:isMeta data))
   :timestamp (:timestamp data)
   :level (:level data)
   :compact-metadata (when-let [cm (:compactMetadata data)]
                       {:trigger (:trigger cm)
                        :preTokens (:preTokens cm)})})

(s/defn parse-summary-message :- c.schema/SummaryMessage
  [data :- s/Any
   project-id :- c.schema/ProjectId
   session-id :- c.schema/SessionId
   message-id :- c.schema/MessageId
   idx :- s/Int
   line :- s/Str]
  {:typename "SummaryMessage"
   :id (c.util/encode-id "Message" (str project-id "/" session-id "/" idx))
   :project-id project-id
   :session-id session-id
   :message-id message-id
   :raw-message line
   :summary (:summary data)
   :leaf-uuid (:leafUuid data)})

(s/defn parse-unknown-message :- c.schema/UnknownMessage
  [project-id :- c.schema/ProjectId
   session-id :- c.schema/SessionId
   message-id :- c.schema/MessageId
   idx :- s/Int
   line :- s/Str]
  {:typename "UnknownMessage"
   :id (c.util/encode-id "Message" (str project-id "/" session-id "/" idx))
   :project-id project-id
   :session-id session-id
   :message-id message-id
   :raw-message line})

(s/defn parse-broken-message :- c.schema/BrokenMessage
  [project-id :- c.schema/ProjectId
   session-id :- c.schema/SessionId
   idx :- s/Int
   line :- s/Str]
  {:typename "BrokenMessage"
   :id (c.util/encode-id "Message" (str project-id "/" session-id "/" idx))
   :project-id project-id
   :session-id session-id
   :message-id (str idx)
   :raw-message line})

(s/defn parse-message :- c.schema/Message
  [data :- s/Any
   project-id :- c.schema/ProjectId
   session-id :- c.schema/SessionId
   message-id :- c.schema/MessageId
   idx :- s/Int
   line :- s/Str
   stringify-fn :- s/Any]
  (case (:type data)
    "user" (parse-user-message data project-id session-id message-id idx line stringify-fn)
    "assistant" (parse-assistant-message data project-id session-id message-id idx line stringify-fn)
    "file-history-snapshot" (parse-file-history-snapshot-message data project-id session-id message-id idx line stringify-fn)
    "queue-operation" (parse-queue-operation-message data project-id session-id message-id idx line)
    "system" (parse-system-message data project-id session-id message-id idx line)
    "summary" (parse-summary-message data project-id session-id message-id idx line)
    (parse-unknown-message project-id session-id message-id idx line)))

(s/defn make-project :- c.schema/Project
  [project-path :- s/Str]
  (let [project-id (c.util/path->slug project-path)]
    {:typename "Project"
     :id (c.util/encode-id "Project" project-id)
     :projectId project-id
     :name project-path}))

(s/defn make-session :- c.schema/Session
  [project-id :- c.schema/ProjectId
   session-id :- c.schema/SessionId
   created-at :- c.schema/Timestamp]
  {:typename "Session"
   :id (c.util/encode-id "Session" (str project-id "/" session-id))
   :projectId project-id
   :sessionId session-id
   :createdAt created-at})

(s/defn claude-json->projects :- [c.schema/Project]
  "Projects of the configuration. Paths with the same slug share one session
  directory and one ID, so only the first of them is returned."
  [claude-json :- c.schema/ClaudeJson]
  (->> (:projects claude-json)
       (map (fn [[k _v]]
              (make-project (subs (str k) 1))))
       (reduce (fn [[seen projects] project]
                 (if (contains? seen (:id project))
                   [seen projects]
                   [(conj seen (:id project)) (conj projects project)]))
               [#{} []])
       second))

(s/defn find-project-by-id :- (s/maybe c.schema/Project)
  [projects :- [c.schema/Project]
   project-id :- c.schema/ProjectId]
  (->> projects
       (filter #(= (:projectId %) project-id))
       first))

(s/defn project-basename :- s/Str
  [project-name :- s/Str]
  (or (not-empty (last (str/split project-name #"/")))
      project-name))

(s/defn messages->tool-results :- {s/Str s/Any}
  [messages :- [s/Any]]
  (->> messages
       (filter #(= "UserMessage" (:typename %)))
       (mapcat (fn [msg]
                 (->> (get-in msg [:user-message :content])
                      (filter #(= "tool_result" (:type %)))
                      (map #(assoc % :source-message-id (:id msg))))))
       (filter :tool-use-id)
       (reduce (fn [m block] (assoc m (:tool-use-id block) block)) {})))

(s/defn count-tool-calls :- s/Int
  [messages :- [s/Any]]
  (->> messages
       (filter #(= "AssistantMessage" (:typename %)))
       (mapcat #(get-in % [:assistant-message :content]))
       (filter #(= "tool_use" (:type %)))
       count))

(s/defn tracked-file-paths :- [s/Str]
  "File paths of the JSON object in the trackedFileBackups field."
  [tracked-file-backups :- (s/maybe s/Str)]
  (let [backups (try (js->clj (js/JSON.parse tracked-file-backups)) (catch :default _ nil))]
    (if (map? backups)
      (vec (keys backups))
      [])))

(defn ^:private text-item? [item]
  (and (some? item)
       (= "text" (gobj/get item "type"))
       (string? (gobj/get item "text"))))

(s/defn tool-result-display-text :- (s/maybe s/Str)
  "Display text for a tool_result content string. A JSON array with at least
  one text item shows the text of its text items, followed by the other items
  in JSON form; any other content is returned unchanged."
  [content :- (s/maybe s/Str)]
  (let [items (when content
                (try (js/JSON.parse content) (catch :default _ nil)))]
    (if (and (array? items) (some text-item? items))
      (->> (concat (keep #(when (text-item? %) (gobj/get % "text")) items)
                   (keep #(when-not (text-item? %) (js/JSON.stringify %)) items))
           (str/join "\n"))
      content)))
