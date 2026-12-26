(ns conao3.ccboard.backend.transcript
  (:require [clojure.string :as str]))

(defn- chat [role content]
  {:type role :message {:role role :content content}})

(defn- system [kind text]
  {:type "system" :subtype kind :content text})

(defn- arguments [value]
  (if (string? value)
    (try (js->clj (js/JSON.parse value) :keywordize-keys true)
         (catch :default _ value))
    value))

(defn- codex-item [{kind :type :keys [role content message summary call_id output] :as item}]
  (case kind
    "message"
    (let [blocks (if (string? content)
                   content
                   (mapv #(if (string? (:text %)) (assoc % :type "text") %) content))]
      (if (#{"assistant" "user"} role)
        (chat role blocks)
        (system role (if (string? blocks) blocks (str/join "\n" (keep :text blocks))))))
    "user_message" (chat "user" message)
    "agent_message" (chat "assistant" message)
    "reasoning" (when-let [texts (seq (keep :text (concat summary content)))]
                  (chat "assistant" [{:type "thinking" :thinking (str/join "\n" texts)}]))
    ("function_call" "custom_tool_call")
    (chat "assistant" [{:type "tool_use" :id call_id :name (:name item)
                        :input (arguments (or (:arguments item) (:input item)))}])
    ("function_call_output" "custom_tool_call_output")
    (chat "user" [{:type "tool_result" :tool_use_id call_id :content output}])
    nil))

(defn normalize [data]
  (let [{kind :type record :Record :keys [payload timestamp]} data]
    (cond
      (= "event" record)
      (assoc (system (:EventType data)
                     (str/join " " (remove nil? [(:Dialect data) (:EventType data)
                                                 (if-let [tools (seq (:ToolNames data))]
                                                   (str/join ", " tools)
                                                   (:ToolName data))
                                                 (get-in data [:Payload :Kind])
                                                 (when-let [n (get-in data [:Payload :Chars])]
                                                   (str n " chars"))
                                                 (get-in data [:Payload :Text])])))
             :timestamp (:Timestamp data))

      (= "summary" record)
      {:type "summary" :summary (str (:ParsedLines data) " parsed, " (:SkippedCount data) " skipped")}

      (= "queue_operation" kind)
      (assoc data :type "queue-operation")

      (= "file_history_snapshot" kind)
      (assoc data :type "file-history-snapshot")

      (= "session_meta" kind)
      (assoc (system "Codex" (:cwd payload)) :timestamp timestamp)

      (#{"response_item" "event_msg"} kind)
      (if-let [item (codex-item payload)]
        (assoc item :timestamp timestamp :messageId (or (:id payload) (:call_id payload)))
        data)

      (and (nil? (:message data)) (#{"user" "assistant"} (:role data)) (:content data))
      (merge data (chat (:role data) (:content data)))

      :else data)))

(defn- block-fields [block]
  (if (string? block)
    [block]
    [(:text block) (:thinking block) (:name block) (:input block) (:content block)]))

(defn- original-offset
  "Offset in text of the character that lower-casing moved to offset in lowered."
  [text lowered offset]
  (if (= (count text) (count lowered))
    offset
    (loop [i 0
           end 0]
      (let [next-end (+ end (count (str/lower-case (.charAt text i))))]
        (if (or (> next-end offset) (>= i (count text)))
          i
          (recur (inc i) next-end))))))

(defn- cut-snippet [needle text]
  (let [lowered (str/lower-case text)]
    (when-let [start (str/index-of lowered needle)]
      (let [first-idx (original-offset text lowered start)
            last-idx (original-offset text lowered (+ start (count needle) -1))]
        (subs text (max 0 (- first-idx 40)) (min (count text) (+ last-idx 61)))))))

(defn- literal-needle?
  "True when a match of needle in a displayed text also appears in the raw JSON.
  Excluded are JSON punctuation and escapes, numbers and null, which
  JSON.stringify can write differently, and sigma, whose lower case depends on
  its neighbors."
  [needle]
  (not (or (re-find #"[\u0000-\u001f\u007f\"\\/{}\[\]:,\u03c3\u03c2]" needle)
           (re-matches #"[-+.0-9e]*" needle)
           (str/includes? "null" needle))))

(defn- cannot-match?
  "True when the raw record shows that no displayed text contains needle, so
  that it need not be parsed. normalize adds text to Record and session_meta."
  [needle line]
  (and (not (str/includes? (str/lower-case line) needle))
       (literal-needle? needle)
       (not (str/includes? line "\\u"))
       (not (str/includes? line "Record"))
       (not (str/includes? line "session_meta"))))

(defn- search-record [needle line]
  ;; Search decoded strings so escaped quotes and newlines match as displayed.
  (let [data (try (normalize (js->clj (js/JSON.parse line) :keywordize-keys true))
                  (catch :default _ nil))
        blocks (get-in data [:message :content])
        fields (concat [(:summary data) (:content data) (:subtype data)]
                       (if (sequential? blocks)
                         (mapcat block-fields blocks)
                         [blocks]))]
    (some (fn [value]
            (when (some? value)
              (cut-snippet needle (if (string? value) value (js/JSON.stringify (clj->js value))))))
          (if (some some? fields) fields [line]))))

(defn snippet [needle line]
  (when-not (cannot-match? needle line)
    (search-record needle line)))
