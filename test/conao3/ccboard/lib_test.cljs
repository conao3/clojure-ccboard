(ns conao3.ccboard.lib-test
  (:require
   [cljs.test :refer [deftest is testing]]
   [conao3.ccboard.lib :as c.lib]
   [conao3.ccboard.util :as c.util]
   [schema.core :as s]))

(s/set-fn-validation! true)

(defn stringify [x]
  (js/JSON.stringify (clj->js x)))

(deftest parse-user-message-test
  (testing "parses user message with string content"
    (let [data {:type "user"
                :uuid "uuid-123"
                :parentUuid "parent-uuid"
                :isSidechain false
                :userType "human"
                :cwd "/home/user"
                :version "1.0.0"
                :gitBranch "main"
                :timestamp "2024-01-01T00:00:00Z"
                :message {:role "user" :content "Hello, world!"}}
          result (c.lib/parse-user-message data "project-id" "session-id" "uuid-123" 0 "{}" stringify)]
      (is (= "UserMessage" (:typename result)))
      (is (= "project-id" (:project-id result)))
      (is (= "session-id" (:session-id result)))
      (is (= "uuid-123" (:message-id result)))
      (is (= "parent-uuid" (:parent-uuid result)))
      (is (false? (:is-sidechain result)))
      (is (= "human" (:user-type result)))
      (is (= "/home/user" (:cwd result)))
      (is (= "1.0.0" (:version result)))
      (is (= "main" (:git-branch result)))
      (is (= "2024-01-01T00:00:00Z" (:timestamp result)))
      (is (= "user" (-> result :message :role)))
      (is (= 1 (count (-> result :message :content))))
      (is (= "text" (-> result :message :content first :type)))
      (is (= "Hello, world!" (-> result :message :content first :text)))))

  (testing "parses user message with array content"
    (let [data {:type "user"
                :uuid "uuid-456"
                :message {:role "user"
                          :content [{:type "text" :text "First block"}
                                    {:type "tool_result" :tool_use_id "tool-1" :content {:result "ok"}}]}}
          result (c.lib/parse-user-message data "proj" "sess" "uuid-456" 1 "{}" stringify)]
      (is (= 2 (count (-> result :message :content))))
      (is (= "text" (-> result :message :content first :type)))
      (is (= "First block" (-> result :message :content first :text)))
      (is (= "tool_result" (-> result :message :content second :type)))
      (is (= "tool-1" (-> result :message :content second :tool_use_id)))
      (is (= "{\"result\":\"ok\"}" (-> result :message :content second :content)))))

  (testing "keeps string tool result content as is"
    (let [data {:type "user"
                :uuid "uuid-str"
                :message {:role "user"
                          :content [{:type "tool_result" :tool_use_id "tool-1" :content "say \"hi\"\nbye"}]}}
          result (c.lib/parse-user-message data "proj" "sess" "uuid-str" 1 "{}" stringify)]
      (is (= "say \"hi\"\nbye" (-> result :message :content first :content)))))

  (testing "parses thinking metadata"
    (let [data {:type "user"
                :uuid "uuid-789"
                :message {:role "user" :content "test"}
                :thinkingMetadata {:level "high" :disabled false :triggers ["trigger1"]}}
          result (c.lib/parse-user-message data "proj" "sess" "uuid-789" 2 "{}" stringify)]
      (is (= "high" (-> result :thinking-metadata :level)))
      (is (false? (-> result :thinking-metadata :disabled)))
      (is (= ["trigger1"] (-> result :thinking-metadata :triggers))))))

(deftest parse-assistant-message-test
  (testing "parses assistant message with text content"
    (let [data {:type "assistant"
                :uuid "uuid-asst"
                :parentUuid "parent-uuid"
                :isSidechain false
                :userType "assistant"
                :cwd "/home/user"
                :version "1.0.0"
                :gitBranch "main"
                :requestId "req-123"
                :timestamp "2024-01-01T00:00:00Z"
                :message {:model "claude-3"
                          :id "msg-id"
                          :type "message"
                          :role "assistant"
                          :content [{:type "text" :text "Hello!"}]
                          :stop_reason "end_turn"
                          :usage {:input_tokens 100
                                  :output_tokens 50
                                  :cache_creation_input_tokens 10
                                  :cache_read_input_tokens 5}}}
          result (c.lib/parse-assistant-message data "proj" "sess" "uuid-asst" 0 "{}" stringify)]
      (is (= "AssistantMessage" (:typename result)))
      (is (= "proj" (:project-id result)))
      (is (= "sess" (:session-id result)))
      (is (= "uuid-asst" (:message-id result)))
      (is (= "req-123" (:request-id result)))
      (is (= "claude-3" (-> result :message :model)))
      (is (= "msg-id" (-> result :message :message-id)))
      (is (= "assistant" (-> result :message :role)))
      (is (= "end_turn" (-> result :message :stop_reason)))
      (is (= 100 (-> result :message :usage :input_tokens)))
      (is (= 50 (-> result :message :usage :output_tokens)))))

  (testing "parses assistant message with tool use"
    (let [data {:type "assistant"
                :uuid "uuid-tool"
                :message {:model "claude-3"
                          :role "assistant"
                          :content [{:type "tool_use"
                                     :id "tool-use-id"
                                     :name "read_file"
                                     :input {:path "/home/user/file.txt"}}]
                          :usage {}}}
          result (c.lib/parse-assistant-message data "proj" "sess" "uuid-tool" 1 "{}" stringify)]
      (is (= 1 (count (-> result :message :content))))
      (is (= "tool_use" (-> result :message :content first :type)))
      (is (= "tool-use-id" (-> result :message :content first :id)))
      (is (= "read_file" (-> result :message :content first :name)))
      (is (some? (-> result :message :content first :input)))))

  (testing "parses assistant message with thinking"
    (let [data {:type "assistant"
                :uuid "uuid-think"
                :message {:model "claude-3"
                          :role "assistant"
                          :content [{:type "thinking"
                                     :thinking "Let me think about this..."
                                     :signature "sig-123"}]
                          :usage {}}}
          result (c.lib/parse-assistant-message data "proj" "sess" "uuid-think" 2 "{}" stringify)]
      (is (= "thinking" (-> result :message :content first :type)))
      (is (= "Let me think about this..." (-> result :message :content first :thinking)))
      (is (= "sig-123" (-> result :message :content first :signature))))))

(deftest parse-system-message-test
  (testing "parses system message"
    (let [data {:type "system"
                :uuid "uuid-sys"
                :parentUuid "parent"
                :logicalParentUuid "logical-parent"
                :isSidechain true
                :userType "system"
                :cwd "/home"
                :version "1.0.0"
                :gitBranch "main"
                :subtype "info"
                :content "System message content"
                :isMeta true
                :timestamp "2024-01-01T00:00:00Z"
                :level "info"
                :compactMetadata {:trigger "auto" :preTokens 100}}
          result (c.lib/parse-system-message data "proj" "sess" "uuid-sys" 0 "{}")]
      (is (= "SystemMessage" (:typename result)))
      (is (= "parent" (:parent-uuid result)))
      (is (= "logical-parent" (:logical-parent-uuid result)))
      (is (true? (:is-sidechain result)))
      (is (= "info" (:subtype result)))
      (is (= "System message content" (:content result)))
      (is (true? (:is-meta result)))
      (is (= "info" (:level result)))
      (is (= "auto" (-> result :compact-metadata :trigger)))
      (is (= 100 (-> result :compact-metadata :preTokens))))))

(deftest parse-summary-message-test
  (testing "parses summary message"
    (let [data {:type "summary"
                :uuid "uuid-sum"
                :summary "This is a summary"
                :leafUuid "leaf-uuid"}
          result (c.lib/parse-summary-message data "proj" "sess" "uuid-sum" 0 "{}")]
      (is (= "SummaryMessage" (:typename result)))
      (is (= "This is a summary" (:summary result)))
      (is (= "leaf-uuid" (:leaf-uuid result))))))

(deftest parse-file-history-snapshot-message-test
  (testing "parses file history snapshot message"
    (let [data {:type "file-history-snapshot"
                :uuid "uuid-fhs"
                :snapshot {:messageId "msg-id"
                           :trackedFileBackups {:file1 "backup1"}
                           :timestamp "2024-01-01T00:00:00Z"}
                :isSnapshotUpdate true}
          result (c.lib/parse-file-history-snapshot-message data "proj" "sess" "uuid-fhs" 0 "{}" stringify)]
      (is (= "FileHistorySnapshotMessage" (:typename result)))
      (is (= "msg-id" (-> result :snapshot :message-id)))
      (is (some? (-> result :snapshot :tracked-file-backups)))
      (is (= "2024-01-01T00:00:00Z" (-> result :snapshot :timestamp)))
      (is (true? (:is-snapshot-update result))))))

(deftest parse-queue-operation-message-test
  (testing "parses queue operation message"
    (let [data {:type "queue-operation"
                :uuid "uuid-queue"
                :operation "enqueue"
                :timestamp "2024-01-01T00:00:00Z"
                :content "queue content"
                :sessionId "queue-session-id"}
          result (c.lib/parse-queue-operation-message data "proj" "sess" "uuid-queue" 0 "{}")]
      (is (= "QueueOperationMessage" (:typename result)))
      (is (= "enqueue" (:operation result)))
      (is (= "2024-01-01T00:00:00Z" (:timestamp result)))
      (is (= "queue content" (:content result)))
      (is (= "queue-session-id" (:queue-session-id result))))))

(deftest parse-unknown-message-test
  (testing "parses unknown message"
    (let [result (c.lib/parse-unknown-message "proj" "sess" "msg-id" 0 "raw line")]
      (is (= "UnknownMessage" (:typename result)))
      (is (= "proj" (:project-id result)))
      (is (= "sess" (:session-id result)))
      (is (= "msg-id" (:message-id result)))
      (is (= "raw line" (:raw-message result))))))

(deftest parse-broken-message-test
  (testing "parses broken message with index as id"
    (let [result (c.lib/parse-broken-message "proj" "sess" 5 "broken json")]
      (is (= "BrokenMessage" (:typename result)))
      (is (= "proj" (:project-id result)))
      (is (= "sess" (:session-id result)))
      (is (= "5" (:message-id result)))
      (is (= "broken json" (:raw-message result))))))

(deftest parse-message-test
  (testing "dispatches to correct parser based on type"
    (let [user-data {:type "user" :uuid "u1" :message {:role "user" :content "hi"}}
          assistant-data {:type "assistant" :uuid "a1" :message {:role "assistant" :content [] :usage {}}}
          system-data {:type "system" :uuid "s1"}
          summary-data {:type "summary" :uuid "sum1" :summary "sum" :leafUuid "leaf"}
          unknown-data {:type "something-else" :uuid "x1"}]

      (is (= "UserMessage" (:typename (c.lib/parse-message user-data "p" "s" "u1" 0 "{}" stringify))))
      (is (= "AssistantMessage" (:typename (c.lib/parse-message assistant-data "p" "s" "a1" 1 "{}" stringify))))
      (is (= "SystemMessage" (:typename (c.lib/parse-message system-data "p" "s" "s1" 2 "{}" stringify))))
      (is (= "SummaryMessage" (:typename (c.lib/parse-message summary-data "p" "s" "sum1" 3 "{}" stringify))))
      (is (= "UnknownMessage" (:typename (c.lib/parse-message unknown-data "p" "s" "x1" 4 "{}" stringify)))))))

(deftest make-project-test
  (testing "creates project from path"
    (let [result (c.lib/make-project "/home/user/myproject")]
      (is (= "Project" (:typename result)))
      (is (= "-home-user-myproject" (:projectId result)))
      (is (= "/home/user/myproject" (:name result)))
      (is (some? (:id result))))))

(deftest make-session-test
  (testing "creates session"
    (let [result (c.lib/make-session "project-id" "session-id" "2024-01-01T00:00:00Z")]
      (is (= "Session" (:typename result)))
      (is (= "project-id" (:projectId result)))
      (is (= "session-id" (:sessionId result)))
      (is (= "2024-01-01T00:00:00Z" (:createdAt result)))
      (is (some? (:id result))))))

(deftest claude-json->projects-test
  (testing "converts claude json to projects"
    (let [claude-json {:projects {(keyword "/home/user/proj1") {:some "data"}
                                  (keyword "/home/user/proj2") {:other "data"}}}
          result (c.lib/claude-json->projects claude-json)]
      (is (= 2 (count result)))
      (is (every? #(= "Project" (:typename %)) result))
      (is (some #(= "/home/user/proj1" (:name %)) result))
      (is (some #(= "/home/user/proj2" (:name %)) result)))))

(deftest find-project-by-id-test
  (testing "finds project by projectId"
    (let [projects [{:typename "Project" :id "id1" :projectId "proj-1" :name "/path/1"}
                    {:typename "Project" :id "id2" :projectId "proj-2" :name "/path/2"}
                    {:typename "Project" :id "id3" :projectId "proj-3" :name "/path/3"}]]
      (is (= "proj-2" (:projectId (c.lib/find-project-by-id projects "proj-2"))))
      (is (nil? (c.lib/find-project-by-id projects "proj-99"))))))

(def ^:private queried-messages
  (mapv c.util/->kebab-case-keyword-map
        [{"__typename" "AssistantMessage"
          "id" "a1"
          "assistantMessage" {"content" [{"type" "text" "text" "Editing."}
                                         {"type" "tool_use" "id" "tool-1" "name" "Edit"}]}}
         {"__typename" "UserMessage"
          "id" "u1"
          "userMessage" {"content" [{"type" "tool_result"
                                     "tool_use_id" "tool-1"
                                     "content" "updated"
                                     "toolUseResult" {"filePath" "/a.txt"
                                                      "structuredPatch" [{"oldStart" 12 "newStart" 12 "lines" ["-a" "+b"]}]}}]}}
         {"__typename" "UserMessage"
          "id" "u2"
          "userMessage" {"content" [{"type" "text" "text" "Thanks."}]}}]))

(deftest messages->tool-results-test
  (testing "indexes the tool results by tool use id"
    (is (= {"tool-1" {:type "tool_result"
                      :tool-use-id "tool-1"
                      :content "updated"
                      :tool-use-result {:file-path "/a.txt"
                                        :structured-patch [{:old-start 12 :new-start 12 :lines ["-a" "+b"]}]}
                      :source-message-id "u1"}}
           (c.lib/messages->tool-results queried-messages)))))

(deftest count-tool-calls-test
  (testing "counts the tool use blocks of assistant messages"
    (is (= 1 (c.lib/count-tool-calls queried-messages)))))

(defn- parse-line [line]
  (c.lib/parse-message (js->clj (js/JSON.parse line) :keywordize-keys true)
                       "proj" "sess" "msg-id" 0 line stringify))

(def ^:private sub-agent-tool-result-line
  "{\"type\":\"user\",\"message\":{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\"toolu_1\",\"content\":[{\"type\":\"text\",\"text\":\"done\"}]}]},\"toolUseResult\":{\"status\":\"completed\",\"prompt\":\"...\",\"agentId\":\"a1\",\"content\":[{\"type\":\"text\",\"text\":\"done\"}],\"totalDurationMs\":1200,\"totalTokens\":3400,\"totalToolUseCount\":5,\"usage\":{\"input_tokens\":10}}}")

(deftest parse-tool-use-result-non-string-fields-test
  (testing "a sub-agent tool result object parses as a user message"
    (let [result (parse-line sub-agent-tool-result-line)
          tool-use-result (-> result :message :content first :toolUseResult)]
      (is (= "UserMessage" (:typename result)))
      (is (string? (:content tool-use-result)))
      (is (= [{:type "text" :text "done"}]
             (js->clj (js/JSON.parse (:content tool-use-result)) :keywordize-keys true)))
      (is (= #{:type :filePath :oldString :newString :content :structuredPatch}
             (set (keys tool-use-result))))))
  (testing "a string toolUseResult parses as a user message without a tool-use result"
    (let [line (stringify {:type "user"
                           :message {:role "user"
                                     :content [{:type "tool_result"
                                                :tool_use_id "toolu_1"
                                                :content "Error: failed"}]}
                           :toolUseResult "Error: failed"})
          result (parse-line line)]
      (is (= "UserMessage" (:typename result)))
      (is (nil? (-> result :message :content first :toolUseResult)))))
  (testing "non-string scalar fields and malformed structured patches become nil"
    (let [line (stringify {:type "user"
                           :message {:role "user"
                                     :content [{:type "tool_result" :tool_use_id "toolu_1" :content "ok"}]}
                           :toolUseResult {:type 1
                                           :filePath {:a 1}
                                           :oldString ["x"]
                                           :newString true
                                           :content "text"
                                           :structuredPatch [{:oldStart "1"}]}})
          tool-use-result (-> (parse-line line) :message :content first :toolUseResult)]
      (is (= {:type nil :filePath nil :oldString nil :newString nil
              :content "text" :structuredPatch nil}
             tool-use-result))))
  (testing "a well-formed structured patch is kept"
    (let [hunk {:oldStart 1 :oldLines 1 :newStart 1 :newLines 1 :lines ["-a" "+b"]}
          line (stringify {:type "user"
                           :message {:role "user"
                                     :content [{:type "tool_result" :tool_use_id "toolu_1" :content "ok"}]}
                           :toolUseResult {:type "update" :filePath "/a" :structuredPatch [hunk]}})
          tool-use-result (-> (parse-line line) :message :content first :toolUseResult)]
      (is (= [hunk] (:structuredPatch tool-use-result))))))

(deftest tool-result-display-text-test
  (testing "text-only array shows the joined text"
    (is (= "first\nsecond"
           (c.lib/tool-result-display-text
            (stringify [{:type "text" :text "first"} {:type "text" :text "second"}])))))
  (testing "text plus image shows the text followed by the image in JSON form"
    (let [image {:type "image" :source {:type "base64" :media_type "image/png" :data "AAAA"}}]
      (is (= (str "caption\n" (stringify image))
             (c.lib/tool-result-display-text
              (stringify [{:type "text" :text "caption"} image]))))))
  (testing "image-only array keeps its JSON form"
    (let [content (stringify [{:type "image" :source {:type "base64" :media_type "image/png" :data "AAAA"}}])]
      (is (= content (c.lib/tool-result-display-text content)))))
  (testing "plain string stays unchanged"
    (is (= "plain output" (c.lib/tool-result-display-text "plain output")))))

(deftest make-project-non-latin1-path-test
  (testing "a path outside Latin-1 gets an encodable id and keeps its name"
    (let [path "/home/me/\u30d7\u30ed"
          project (c.lib/make-project path)]
      (is (= path (:name project)))
      (is (= {:node-type "Project" :raw-id "-home-me---"} (c.util/decode-id (:id project)))))))

(deftest claude-json->projects-edge-cases-test
  (testing "configuration without projects has no projects"
    (is (= [] (c.lib/claude-json->projects {:numStartups 1})))
    (is (= [] (c.lib/claude-json->projects {:projects nil}))))
  (testing "paths sharing one session directory form one project"
    (is (= ["-w-a-b" "-w-c"]
           (mapv :projectId (c.lib/claude-json->projects
                             {:projects (array-map (keyword "/w/a.b") {}
                                                   (keyword "/w/a-b") {}
                                                   (keyword "/w/c") {})}))))))

(deftest project-basename-test
  (is (= "app" (c.lib/project-basename "/home/me/app")))
  (is (= "/" (c.lib/project-basename "/"))))

(deftest message-content-shapes-test
  (let [parse (fn [message-type content]
                (-> (c.lib/parse-message {:type message-type :message {:content content}}
                                         "p" "s" "m" 0 "{}" pr-str)
                    :message :content))]
    (doseq [message-type ["user" "assistant"]]
      (testing (str message-type " text content is one text block")
        (is (= [["text" "hello"]] (map (juxt :type :text) (parse message-type "hello"))))
        (is (= [["text" "hello"]] (map (juxt :type :text) (parse message-type ["hello"])))))
      (testing (str message-type " content that is not a list of blocks is empty")
        (is (= [] (parse message-type nil)))
        (is (= [] (parse message-type {:type "text"}))))
      (testing (str message-type " blocks without a type are kept")
        (is (= [[nil "hello"]] (map (juxt :type :text) (parse message-type [{:text "hello"}]))))))))

(deftest tracked-file-paths-test
  (testing "returns the keys of a backups object"
    (is (= ["/a/b" "c"] (c.lib/tracked-file-paths "{\"/a/b\":{},\"c\":{}}"))))
  (testing "returns no paths for any other value"
    (doseq [value [nil "" "null" "[1]" "1" "\"abc\"" "{"]]
      (is (= [] (c.lib/tracked-file-paths value)) (pr-str value)))))
