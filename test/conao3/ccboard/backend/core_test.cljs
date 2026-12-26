(ns conao3.ccboard.backend.core-test
  (:require
   ["@apollo/server" :as apollo]
   ["express" :as express]
   ["node:fs" :as fs]
   ["node:http" :as http]
   ["node:os" :as os]
   ["node:path" :as path]
   [cljs.test :refer [async deftest is testing]]
   [clojure.string :as str]
   [conao3.ccboard.backend.core :as c.backend]
   [conao3.ccboard.backend.transcript :as transcript]
   [conao3.ccboard.lib :as c.lib]
   [conao3.ccboard.util :as c.util]))

(deftest bind-host-test
  (testing "unset or empty HOST binds to IPv4 loopback"
    (is (= "127.0.0.1" (c.backend/bind-host nil)))
    (is (= "127.0.0.1" (c.backend/bind-host ""))))
  (testing "explicit HOST selects the requested interface"
    (is (= "0.0.0.0" (c.backend/bind-host "0.0.0.0")))
    (is (= "192.0.2.1" (c.backend/bind-host "192.0.2.1")))))

(deftest tool-use-id-resolver-test
  (testing "resolves tool_use_id of the blocks converted to camelCase keys"
    (let [block (-> {:type "tool_result" :tool_use_id "tool-1"}
                    c.util/->camelCaseKeywordMap
                    clj->js)]
      (doseq [type-name ["UserMessageContent" "AssistantMessageContent"]]
        (let [resolve-fn (get-in c.backend/resolvers [type-name "tool_use_id"])]
          (is (= "tool-1" (resolve-fn block))))))))

(deftest assistant-message-resolvers-test
  (testing "resolves the snake_case fields of the messages converted to camelCase keys"
    (let [usage {:input_tokens 1
                 :cache_creation_input_tokens 2
                 :cache_read_input_tokens 3
                 :cache_creation {:ephemeral_5m_input_tokens 4
                                  :ephemeral_1h_input_tokens 5}
                 :output_tokens 6
                 :service_tier "standard"}
          data {:type "assistant"
                :uuid "a1"
                :message {:role "assistant"
                          :content []
                          :stop_reason "end_turn"
                          :stop_sequence "END"
                          :usage usage}}
          message (-> (c.lib/parse-assistant-message data "p" "s" "a1" 0 "{}" identity)
                      c.util/->camelCaseKeywordMap
                      clj->js
                      (aget "message"))
          resolve-field (fn [type-name obj field]
                          ((get-in c.backend/resolvers [type-name (name field)]) obj))]
      (doseq [field [:stop_reason :stop_sequence]]
        (is (= (get-in data [:message field]) (resolve-field "AssistantMessageMessage" message field))))
      (doseq [field [:input_tokens :cache_creation_input_tokens :cache_read_input_tokens :output_tokens :service_tier]]
        (is (= (get usage field) (resolve-field "AssistantMessageUsage" (aget message "usage") field))))
      (let [cache-creation (resolve-field "AssistantMessageUsage" (aget message "usage") :cache_creation)]
        (doseq [field [:ephemeral_5m_input_tokens :ephemeral_1h_input_tokens]]
          (is (= (get-in usage [:cache_creation field]) (resolve-field "CacheCreation" cache-creation field))))))))

(defn- make-temp-dir [prefix]
  (.mkdtempSync fs (.join path (.tmpdir os) prefix)))

(deftest assistant-message-without-request-id-test
  (testing "a query selecting requestId returns null for an assistant line without requestId"
    (async done
      (let [home (make-temp-dir "ccboard-home-")
            original-home (.. js/process -env -HOME)
            project-dir (.join path home ".claude" "projects" "proj")
            line (js/JSON.stringify
                  (clj->js {:type "assistant"
                            :uuid "a1"
                            :sessionId "sess"
                            :timestamp "2024-01-01T00:00:00Z"
                            :cwd "/tmp"
                            :userType "external"
                            :version "1.0.0"
                            :message {:role "assistant"
                                      :content [{:type "text" :text "hi"}]
                                      :usage {:input_tokens 1 :output_tokens 2}}}))
            server (apollo/ApolloServer.
                    #js {:typeDefs (.readFileSync fs "resources/schema.graphql" "utf-8")
                         :resolvers (clj->js c.backend/resolvers)})
            cleanup (fn []
                      (aset (.-env js/process) "HOME" original-home)
                      (.rmSync fs home #js {:recursive true :force true})
                      (done))]
        (.mkdirSync fs project-dir #js {:recursive true})
        (.writeFileSync fs (.join path project-dir "sess.jsonl") (str line "\n"))
        (aset (.-env js/process) "HOME" home)
        (-> (.executeOperation server
                               #js {:query "query ($id: ID!) { node(id: $id) { __typename ... on AssistantMessage { requestId } } }"
                                    :variables #js {:id (c.util/encode-id "Message" "proj/sess/0")}})
            (.then (fn [^js response]
                     (let [result (.. response -body -singleResult)]
                       (is (nil? (.-errors result)))
                       (is (= "AssistantMessage" (.. result -data -node -__typename)))
                       (is (nil? (.. result -data -node -requestId))))))
            (.catch (fn [e] (is (nil? e))))
            (.finally cleanup))))))

(deftest spa-fallback-under-dot-directory-test
  (testing "serves index.html for a non-API route when public-dir is below a dot-directory"
    (async done
      (let [parent (.join path (make-temp-dir "ccboard-spa-") ".ccboard-test")
            public-dir (.join path parent "public")
            index-html "<!doctype html><title>ccboard</title>"
            app (express)]
        (.mkdirSync fs public-dir #js {:recursive true})
        (.writeFileSync fs (.join path public-dir "index.html") index-html)
        (.get app "{*path}" (c.backend/spa-fallback-handler public-dir))
        (let [server (.listen app 0 "127.0.0.1")
              cleanup (fn []
                        (.close server)
                        (.rmSync fs (.dirname path parent) #js {:recursive true :force true})
                        (done))]
          (.on server "listening"
               (fn []
                 (let [port (.-port (.address server))]
                   (-> (js/fetch (str "http://127.0.0.1:" port "/projects/x/sessions/y"))
                       (.then (fn [^js response]
                                (is (= 200 (.-status response)))
                                (.text response)))
                       (.then (fn [body] (is (= index-html body))))
                       (.catch (fn [e] (is (nil? e))))
                       (.finally cleanup))))))))))

(defn- synthetic-home [prefix test-fn done]
  (let [home (make-temp-dir prefix)
        env (.-env js/process)
        vars ["HOME" "CODEX_HOME" "CCBOARD_INSPECT_DIR" "CAGENT_SESSION_DIR"]
        saved (mapv #(aget env %) vars)]
    (doseq [k vars] (js-delete env k))
    (aset env "CAGENT_SESSION_DIR" (.join path home "sessions"))
    (aset env "HOME" home)
    (-> (js/Promise.resolve nil)
        (.then #(test-fn home))
        (.catch (fn [error] (is (nil? error) (str error))))
        (.finally (fn []
                    (doseq [[k v] (map vector vars saved)]
                      (if (some? v) (aset env k v) (js-delete env k)))
                    (.rmSync fs home #js {:recursive true :force true})
                    (done))))))

(defn- graphql-test-server []
  (apollo/ApolloServer.
   #js {:typeDefs (.readFileSync fs "resources/schema.graphql" "utf-8")
        :resolvers (clj->js c.backend/resolvers)}))

(defn- graphql-data [^js server query variables]
  (-> (.executeOperation server #js {:query query :variables (clj->js variables)})
      (.then (fn [^js response]
               ;; GraphQL uses null-prototype objects for execution data.
               (let [result (-> (.. response -body -singleResult)
                                js/JSON.stringify
                                js/JSON.parse
                                (js->clj :keywordize-keys true))]
                 (is (empty? (:errors result)) (pr-str (mapv :message (:errors result))))
                 (:data result))))))

(def ^:private message-page-query
  "query ($id: ID!, $first: Int, $after: String, $last: Int, $before: String) {
    node(id: $id) { ... on Session {
      messages(first: $first, after: $after, last: $last, before: $before) {
        edges { cursor node { id messageId rawMessage __typename } }
        pageInfo { hasNextPage hasPreviousPage startCursor endCursor }
      }
    } }
  }")

(def ^:private message-node-query
  "query ($id: ID!) { node(id: $id) { ... on Message { id messageId rawMessage __typename } } }")

(deftest message-pagination-and-lookup-test
  (async done
    (synthetic-home
     "ccboard-messages-"
     (fn [home]
       (let [project-dir (.join path home ".claude" "projects" "proj")
             server (graphql-test-server)
             session-id (c.util/encode-id "Session" "proj/sess")
             cursor c.util/encode-cursor
             cases [[{} ["a" "1" "c" "d" "e" "f" "g"] [false false]]
                    [{:first 2 :after (cursor 2)} ["d" "e"] [true true]]
                    [{:last 3} ["e" "f" "g"] [false true]]
                    [{:last 2 :before (cursor 4) :after (cursor 0)} ["c" "d"] [true true]]
                    [{:before (cursor 2)} ["a" "1"] [true false]]
                    [{:first 1 :last 3} ["a"] [true false]]
                    [{:after "!" :first 1} ["a"] [true false]]
                    [{:before (cursor 0)} [] [true false]]
                    [{:after (cursor 100)} [] [false true]]
                    [{:first 0} [] [true false]]
                    [{:last -1} [] [false true]]]]
         (.mkdirSync fs project-dir #js {:recursive true})
         (.writeFileSync fs (.join path project-dir "sess.jsonl")
                         (str "{\"uuid\":\"a\"}\r\n\r\ninvalid JSON\r\n"
                              "{\"uuid\":\"c\"}\r\n{\"uuid\":\"d\"}\r\n{\"uuid\":\"e\"}\r\n"
                              "{\"uuid\":\"f\"}\r\n{\"uuid\":\"g\"}"))
         (-> (reduce
              (fn [result [opts expected-ids [has-next? has-previous?]]]
                (.then result
                       (fn []
                         (-> (graphql-data server message-page-query (assoc opts :id session-id))
                             (.then
                              (fn [data]
                                (let [{:keys [edges pageInfo]} (get-in data [:node :messages])]
                                  (is (= expected-ids (mapv (comp :messageId :node) edges)) (pr-str opts))
                                  (is (= {:hasNextPage has-next?
                                          :hasPreviousPage has-previous?
                                          :startCursor (:cursor (first edges))
                                          :endCursor (:cursor (peek edges))}
                                         pageInfo)
                                      (pr-str opts))
                                  (when (empty? opts)
                                    (let [broken (-> edges second :node)]
                                      (is (= "BrokenMessage" (:__typename broken)))
                                      (is (= "invalid JSON" (:rawMessage broken)))
                                      (is (= (cursor 1) (:cursor (second edges))))
                                      (-> (graphql-data server message-node-query {:id (:id broken)})
                                          (.then #(is (= broken (:node %))))))))))))))
              (js/Promise.resolve nil)
              cases)
             (.then (fn []
                      (let [ids ["!" (c.util/encode-id "Message" "proj/sess/2x")
                                 (c.util/encode-id "Message" "proj/sess/100")
                                 (c.util/encode-id "Message" "proj/absent/0")]]
                        (js/Promise.all
                         (into-array (map (fn [id]
                                            (-> (graphql-data server message-node-query {:id id})
                                                (.then #(is (nil? (:node %)) id))))
                                          ids)))))))))
     done)))

(deftest session-discovery-test
  (async done
    (synthetic-home
     "ccboard-sessions-"
     (fn [home]
       (let [server (graphql-test-server)
             query "{ projects { edges { node { name sessions { edges { node { sessionId } } } } } } }"
             project-dir (.join path home ".claude" "projects" "local-demo")]
         (-> (graphql-data server query {})
             (.then (fn [data]
                      (is (= [] (get-in data [:projects :edges])))
                      (.mkdirSync fs (.join path project-dir "folder.jsonl") #js {:recursive true})
                      (.writeFileSync fs (.join path project-dir "agent-ignored.jsonl") "")
                      (.writeFileSync fs (.join path project-dir "middle.jsonl.part.jsonl") "")
                      (.writeFileSync fs (.join path home ".claude.json")
                                      "{\"projects\":{\"local:demo\":{}}}")
                      (graphql-data server query {})))
             (.then (fn [data]
                      (let [project (get-in data [:projects :edges 0 :node])]
                        (is (= "local:demo" (:name project)))
                        (is (= ["middle.jsonl.part"]
                               (mapv #(get-in % [:node :sessionId]) (get-in project [:sessions :edges])))))))
             (.then (fn []
                      (let [resolve-messages (get-in c.backend/resolvers ["Session" "messages"])]
                        (-> (resolve-messages #js {:projectId "local-demo" :sessionId "folder"} #js {})
                            (.then (fn [page]
                                     (is (= {:edges [] :pageInfo {:hasNextPage false
                                                                 :hasPreviousPage false
                                                                 :startCursor nil :endCursor nil}}
                                            (js->clj page :keywordize-keys true))))))))))))
     done)))

(defn- write-session! [home session-id text]
  (let [project-dir (.join path home ".claude" "projects" "proj")]
    (.mkdirSync fs project-dir #js {:recursive true})
    (.writeFileSync fs (.join path project-dir (str session-id ".jsonl")) text)))

(defn- json-lines [records]
  (apply str (map #(str (js/JSON.stringify (clj->js %)) "\n") records)))

(deftest unicode-line-separator-test
  (async done
    (synthetic-home
     "ccboard-separators-"
     (fn [home]
       (let [server (graphql-test-server)
             ;; The long text makes the first record span several stream chunks.
             text (str "a\u2028b\u2029c" (.repeat "\u3042" 100000))]
         (write-session! home "sess" (json-lines [{:uuid "u0" :text text} {:uuid "u1"}]))
         (-> (graphql-data server message-page-query {:id (c.util/encode-id "Session" "proj/sess")})
             (.then (fn [data]
                      (let [nodes (map :node (get-in data [:node :messages :edges]))]
                        (is (= [["u0" "UnknownMessage"] ["u1" "UnknownMessage"]]
                               (map (juxt :messageId :__typename) nodes)))
                        (is (= text (some-> nodes first :rawMessage js/JSON.parse (.-text)))))
                      (graphql-data server message-node-query
                                    {:id (c.util/encode-id "Message" "proj/sess/1")})))
             (.then #(is (= "u1" (get-in % [:node :messageId])))))))
     done)))

(deftest path-traversal-id-test
  (async done
    (synthetic-home
     "ccboard-traversal-"
     (fn [home]
       (let [server (graphql-test-server)]
         (write-session! home "sess" "{\"uuid\":\"inside\"}\n")
         (.writeFileSync fs (.join path home ".claude" "history.jsonl") "{\"uuid\":\"outside\"}\n")
         (js/Promise.all
          (into-array
           (for [[node-type raw-id] [["Session" "../history"]
                                     ["Message" "../history/0"]
                                     ["Session" "./x"]
                                     ["Session" "proj/a\u0000b"]
                                     ["Message" "proj/a\u0000b/0"]]]
             (-> (graphql-data server "query ($id: ID!) { node(id: $id) { id } }"
                               {:id (c.util/encode-id node-type raw-id)})
                 (.then #(is (= {:node nil} %) (pr-str raw-id)))))))))
     done)))

(def ^:private message-fields-query
  "query ($id: ID!) { node(id: $id) { ... on Session { messages { edges { node {
    __typename messageId
    ... on UserMessage { cwd timestamp userType version
      message { role content { type text } } thinkingMetadata { level } }
    ... on AssistantMessage { cwd timestamp userType version
      assistant: message { model messageId type role content { type text }
        usage { input_tokens output_tokens cache_creation_input_tokens cache_read_input_tokens
          cache_creation { ephemeral_5m_input_tokens ephemeral_1h_input_tokens } } } }
    ... on FileHistorySnapshotMessage { snapshot { messageId trackedFileBackups timestamp } }
    ... on QueueOperationMessage { operation timestamp queueSessionId }
    ... on SystemMessage { userType cwd version subtype systemContent: content timestamp level
      compactMetadata { trigger preTokens } }
    ... on SummaryMessage { summary leafUuid }
  } } } } } }")

(deftest sparse-records-test
  (testing "a record without optional fields keeps its type instead of becoming a null node"
    (async done
      (synthetic-home
       "ccboard-sparse-"
       (fn [home]
         (let [records [{:type "user" :message {:content [{:text "hi"}]} :thinkingMetadata {}}
                        {:type "assistant" :message {:content [{:text "hi"}]
                                                     :usage {:cache_creation {:other 1}}}}
                        {:type "file-history-snapshot"}
                        {:type "queue-operation"}
                        {:type "system" :subtype "turn_duration" :compactMetadata {:other 1}}
                        {:type "summary"}
                        {:type "user" :uuid {:bad 1}}]]
           (write-session! home "sess" (json-lines records))
           (-> (graphql-data (graphql-test-server) message-fields-query
                             {:id (c.util/encode-id "Session" "proj/sess")})
               (.then (fn [data]
                        (let [nodes (mapv :node (get-in data [:node :messages :edges]))]
                          (is (= ["UserMessage" "AssistantMessage" "FileHistorySnapshotMessage"
                                  "QueueOperationMessage" "SystemMessage" "SummaryMessage" "UserMessage"]
                                 (mapv :__typename nodes)))
                          (is (= (mapv str (range 7)) (mapv :messageId nodes)))
                          (is (nil? (get-in nodes [2 :snapshot :trackedFileBackups])))
                          (is (= "turn_duration" (get-in nodes [4 :subtype])))))))))
       done))))

(deftest json-object-keys-test
  (testing "object keys containing slashes survive in the JSON fields"
    (async done
      (synthetic-home
       "ccboard-keys-"
       (fn [home]
         (let [backups {"/home/me/src/a.cljs" {"version" 1}
                        "/home/me/src/b.cljs" {"version" 2}
                        "src/c.cljs" {"version" 3}}
               input {"paths" {"src/c.cljs" true}}]
           (write-session! home "sess"
                           (json-lines [{:type "file-history-snapshot" :snapshot {:trackedFileBackups backups}}
                                        {:type "assistant" :message {:content [{:type "tool_use" :input input}]}}]))
           (-> (graphql-data (graphql-test-server)
                             "query ($id: ID!) { node(id: $id) { ... on Session { messages { edges { node {
                               ... on FileHistorySnapshotMessage { snapshot { trackedFileBackups } }
                               ... on AssistantMessage { message { content { input } } }
                             } } } } } }"
                             {:id (c.util/encode-id "Session" "proj/sess")})
               (.then (fn [data]
                        (let [nodes (mapv :node (get-in data [:node :messages :edges]))
                              parse #(js->clj (js/JSON.parse %))]
                          (is (= backups (parse (get-in nodes [0 :snapshot :trackedFileBackups]))))
                          (is (= input (parse (get-in nodes [1 :message :content 0 :input]))))))))))
       done))))

(deftest origin-middleware-test
  (async done
    (let [app (express)
          ok (fn [_ ^js res] (.sendStatus res 200))]
      (.use app "/api/graphql" (c.backend/origin-middleware false "https://one.test, https://two.test") ok)
      (.use app "/admin/apollo" (c.backend/origin-middleware true nil) ok)
      (let [server (.listen app 0 "127.0.0.1")]
        (.on server "listening"
             (fn []
               (let [base (str "http://127.0.0.1:" (.-port (.address server)))
                     check (fn [path origin status & [headers method]]
                             (-> (js/fetch (str base path)
                                           #js {:method (or method "GET")
                                                :headers (clj->js (cond-> headers origin (assoc "Origin" origin)))})
                                 (.then (fn [^js res]
                                          (is (= status (.-status res)) origin)
                                          (is (= (when-not (= 403 status) origin)
                                                 (.get (.-headers res) "access-control-allow-origin")))))))
                     api "/api/graphql"]
                 (-> (js/Promise.all
                      #js [(check api "https://foreign.test" 403)
                           (check api "null" 403)
                           (check api nil 200 {})
                           (check api base 200)
                           (check api "https://board.test" 200 {"X-Forwarded-Host" "BOARD.test:443"})
                           (check api "http://localhost:8000" 403)
                           (check api "https://two.test" 204 {} "OPTIONS")
                           (check "/admin/apollo" "http://localhost:8000" 200)
                           (check "/admin/apollo" "http://127.0.0.1:8000" 200)])
                     (.catch (fn [e] (is false (str e))))
                     (.finally (fn [] (.close server done)))))))))))

(defn- json-line [record]
  (str (js/JSON.stringify (clj->js record)) "\n"))

(deftest codex-discovery-search-and-tail-test
  (async done
    (synthetic-home
     "ccboard-codex-"
     (fn [home]
       (let [dir (.join path home ".codex" "sessions" "2026" "01" "02")
             file (.join path dir "rollout-demo.jsonl")
             server (graphql-test-server)
             sid (c.util/encode-id "Session" "@codex/2026%2F01%2F02%2Frollout-demo.jsonl")
             query "query ($id: ID!) { node(id: $id) { ... on Session {
                      revision search(text: \"NEEDLE\") { index messageId snippet }
                      messages(first: 2) { pageInfo { endCursor } edges { node {
                        __typename ... on UserMessage { message { content { text } } }
                      } } }
                    } } }"
             item (fn [payload] (json-line {:type "response_item" :payload payload}))
             original (item {:type "message" :role "assistant" :id "same"
                             :content [{:type "output_text" :text "a \"needle\" here"}]})]
         (.mkdirSync fs dir #js {:recursive true})
         (.writeFileSync fs (.join path home ".codex" "secret.jsonl") "{}")
         (.writeFileSync fs file
                         (str (json-line {:type "session_meta" :payload {:cwd "/demo"}})
                              (item {:type "message" :role "user" :id "same"
                                     :content [{:type "input_text" :text "hello"}]})
                              "\ninvalid\n" original))
         (-> (graphql-data server "{ projects { edges { node { name sessions { edges { node { id } } } } } } }" {})
             (.then (fn [data]
                      (let [project (get-in data [:projects :edges 0 :node])]
                        (is (= "Codex" (:name project)))
                        (is (= sid (get-in project [:sessions :edges 0 :node :id]))))
                      (graphql-data server query {:id sid})))
             (.then (fn [{:keys [node]}]
                      (let [edges (get-in node [:messages :edges])
                            hit (first (:search node))]
                        (is (= "SystemMessage" (get-in edges [0 :node :__typename])))
                        (is (= "hello" (get-in edges [1 :node :message :content 0 :text])))
                        (is (= 3 (:index hit)))
                        (is (= "a \"needle\" here" (:snippet hit)))
                        (-> (graphql-data server message-node-query {:id (:messageId hit)})
                            (.then (fn [data]
                                     (is (= "AssistantMessage" (get-in data [:node :__typename])))
                                     (is (= (.trim original) (get-in data [:node :rawMessage])))
                                     (.appendFileSync fs file (json-line {:type "event_msg"
                                                                          :payload {:type "agent_message"
                                                                                    :message "needle again"}}))
                                     (graphql-data server query {:id sid})))
                            (.then (fn [data]
                                     (is (not= (:revision node) (get-in data [:node :revision])))
                                     (is (= [3 4] (mapv :index (get-in data [:node :search]))))
                                     (graphql-data server message-page-query
                                                   {:id sid :after (c.util/encode-cursor 3)})))))))
             (.then (fn [data]
                      (is (= ["AssistantMessage"]
                             (mapv #(get-in % [:node :__typename]) (get-in data [:node :messages :edges]))))
                      (graphql-data server query {:id (c.util/encode-id "Session" "@codex/..%2Fsecret.jsonl")})))
             (.then #(is (nil? (:node %)))))))
     done)))

(deftest normalized-and-tool-records-test
  (async done
    (synthetic-home
     "ccboard-cagent-"
     (fn [home]
       (let [dir (.join path home "sessions" "agent-demo")
             server (graphql-test-server)]
         (.mkdirSync fs dir #js {:recursive true})
         (.writeFileSync fs (.join path dir "output.jsonl")
                         (str (json-line {:Record "event" :Dialect "claude" :EventType "assistant"
                                          :ToolNames ["Read"] :Payload {:Kind "tool_use" :Chars 17}})
                              (json-line {:Record "summary" :ParsedLines 1 :SkippedCount 0})
                              (json-line {:type "response_item"
                                          :payload {:type "function_call" :call_id "x" :name "shell"
                                                    :arguments "{\"cmd\":\"pwd\"}"}})
                              (json-line {:type "response_item"
                                          :payload {:type "function_call_output" :call_id "x" :output "/demo"}})
                              (json-line {:type "assistant" :message {:content [{:type "text" :text "reply"}]}})))
         (-> (graphql-data server
                           "query ($id: ID!) { node(id: $id) { ... on Session {
                             search(text: \"read\") { index } empty: search(text: \" \") { index }
                             messages { edges { node {
                               ... on SystemMessage { content }
                               ... on SummaryMessage { summary }
                               ... on AssistantMessage { a: message { content { id input text } } }
                               ... on UserMessage { u: message { content { tool_use_id content } } }
                             } } }
                           } } }"
                           {:id (c.util/encode-id "Session" "@cagent/agent-demo%2Foutput.jsonl")})
             (.then (fn [{:keys [node]}]
                      (let [nodes (mapv :node (get-in node [:messages :edges]))]
                        (is (= [{:index 0}] (:search node)))
                        (is (= [] (:empty node)))
                        (is (= "claude assistant Read tool_use 17 chars" (:content (first nodes))))
                        (is (= "1 parsed, 0 skipped" (:summary (second nodes))))
                        (is (= "reply" (get-in nodes [4 :a :content 0 :text])))
                        (is (= {:id "x" :text nil :input "{\"cmd\":\"pwd\"}"} (get-in nodes [2 :a :content 0])))
                        (is (= {:tool_use_id "x" :content "/demo"} (get-in nodes [3 :u :content 0])))))))))
     done)))

(deftest inspect-ndjson-discovery-test
  (async done
    (synthetic-home
     "ccboard-inspect-"
     (fn [home]
       (let [dir (.join path home ".inspect-jsonl" "sessions")
             file (.join path dir "export.ndjson")]
         (.mkdirSync fs dir #js {:recursive true})
         (.writeFileSync fs file (json-line {:Record "event" :EventType "response_item"
                                             :Dialect "codex" :Payload {:Kind "output_text" :Chars 42}}))
         (.symlinkSync fs file (.join path dir "duplicate.jsonl"))
         (.writeFileSync fs (.join path dir "notes.txt") "ignored")
         (-> (graphql-data (graphql-test-server)
                           "{ projects { edges { node { name sessions { edges { node {
                              sessionId search(text: \"output_text\") { index }
                            } } } } } } }" {})
             (.then (fn [data]
                      (let [projects (get-in data [:projects :edges])]
                        (is (= ["inspect-jsonl"] (mapv #(get-in % [:node :name]) projects)))
                        (is (= [{:node {:sessionId "export.ndjson" :search [{:index 0}]}}]
                               (get-in projects [0 :node :sessions :edges])))))))))
     done)))


(deftest untrusted-host-test
  (testing "a request whose Host is an unknown DNS name is rejected, with or without Origin"
    (async done
      (let [app (express)]
        (.use app (c.backend/origin-middleware false "https://ui.example.com")
              (fn [_ ^js res] (.sendStatus res 200)))
        (let [server (.listen app 0 "127.0.0.1")
              status (fn [headers]
                       (js/Promise.
                        (fn [resolve! reject!]
                          (-> (.get http #js {:host "127.0.0.1" :port (.-port (.address server))
                                              :headers (clj->js headers)}
                                    (fn [^js res]
                                      (.resume res)
                                      (resolve! (.-statusCode res))))
                              (.on "error" reject!)))))
              cases [[{"Host" "evil.test:3000"} 403]
                     [{"Host" "evil.test:3000" "Origin" "http://evil.test:3000"} 403]
                     [{"Host" "evil.test:3000" "Origin" "http://evil.test:3000"
                       "X-Forwarded-Host" "evil.test:3000"} 403]
                     [{"Host" "localhost.evil.test"} 403]
                     [{"Host" "127.0.0.1.evil.test"} 403]
                     [{"Host" "localhost:3000"} 200]
                     [{"Host" "LOCALHOST:3000" "Origin" "http://localhost:3000"} 200]
                     [{"Host" "192.0.2.1:3000" "Origin" "http://192.0.2.1:3000"} 200]
                     [{"Host" "[::1]:3000"} 200]
                     [{"Host" "ui.example.com"} 200]]]
          (.on server "listening"
               (fn []
                 (-> (js/Promise.all
                      (into-array (map (fn [[headers expected]]
                                         (.then (status headers) #(is (= expected %) (pr-str headers))))
                                       cases)))
                     (.catch (fn [e] (is (nil? e))))
                     (.finally (fn [] (.close server done)))))))))))

(deftest unreadable-claude-json-test
  (testing "a truncated ~/.claude.json is reported and does not hide the other sources"
    (async done
      (let [original-error js/console.error
            errors (atom [])]
        (synthetic-home
         "ccboard-truncated-"
         (fn [home]
           (set! js/console.error #(swap! errors conj %))
           (.mkdirSync fs (.join path home ".codex" "sessions") #js {:recursive true})
           (.writeFileSync fs (.join path home ".claude.json") "{\"projects\":")
           (-> (graphql-data (graphql-test-server) "{ projects { edges { node { name } } } }" {})
               (.then (fn [data]
                        (is (= ["Codex"] (mapv #(get-in % [:node :name]) (get-in data [:projects :edges]))))
                        (is (= 1 (count @errors)))
                        (is (.includes (str (first @errors)) ".claude.json"))))
               (.finally #(set! js/console.error original-error))))
         done)))))

(deftest session-file-name-test
  (testing "every session name can be listed and looked up, and an old ID stays the same"
    (async done
      (synthetic-home
       "ccboard-names-"
       (fn [home]
         (let [server (graphql-test-server)
               names ["plain" "50%25" "caf\u00e9" "100% \u3042"]
               ids {"100% \u3042" "100%25%20%E3%81%82"}]
           (run! #(write-session! home % (json-lines [{:uuid %}])) names)
           (.writeFileSync fs (.join path home ".claude.json") "{\"projects\":{\"proj\":{}}}")
           (.writeFileSync fs (.join path home ".claude" "history.jsonl") "{\"uuid\":\"outside\"}\n")
           (-> (graphql-data server "{ projects { edges { node { sessions { edges { node {
                                       id sessionId messages { edges { node { id messageId } } }
                                     } } } } } } }" {})
               (.then (fn [data]
                        (let [sessions (map :node (get-in data [:projects :edges 0 :node :sessions :edges]))
                              message #(get-in % [:messages :edges 0 :node])]
                          (is (= (into {} (map (fn [n] [n (get ids n n)])) names)
                                 (into {} (map (juxt (comp :messageId message) :sessionId)) sessions)))
                          (js/Promise.all
                           (into-array
                            (map #(-> (graphql-data server message-node-query {:id (:id (message %))})
                                      (.then (fn [{:keys [node]}]
                                               (is (= (:messageId (message %)) (:messageId node))))))
                                 sessions))))))
               (.then (fn []
                        (js/Promise.all
                         (into-array
                          (map #(-> (graphql-data server "query ($id: ID!) { node(id: $id) { id } }"
                                                  {:id (c.util/encode-id "Session" (str "proj/" %))})
                                    (.then (fn [data] (is (= {:node nil} data) %))))
                               ["..%2Fhistory" "%2E%2E%2Fhistory" "%2E%2E" "%00" "%"]))))))))
       done))))

(deftest snippet-after-case-folding-test
  (testing "characters that grow in lower case do not move the snippet off the match"
    (let [text (str (.repeat "\u0130" 60) "needle" (.repeat "x" 80))]
      (is (= (str (.repeat "\u0130" 40) "needle" (.repeat "x" 60))
             (transcript/snippet "needle" (js/JSON.stringify #js {:content text}))))))
  (is (= "a NEEDLE b" (transcript/snippet "needle" "{\"content\":\"a NEEDLE b\"}"))))

(deftest search-prefilter-test
  (testing "skipping a record never loses a match that parsing the record would find"
    (let [lines ["{\"content\":{\"v\":1e400}}"
                 "{\"content\":{\"v\": 1e3, \"w\": 1.0, \"x\": [1, 2], \"y\": 100000000000000000000000}}"
                 "{\"content\":\"a\\/b \\\\ c\\td\\ne\\\"f\"}"
                 "{\"content\":{\"k\":\"tab\\tnew\\nline \\\"q\\\"\"}}"
                 "{\"content\":\"\\u3042 \\u0041bc\"}"
                 "{\"content\":\"\\n\u03a3 x \u0391\u03a3\"}"
                 "{\"content\":{\"a/b\":true,\"c\":null}}"
                 "{\"content\":\"\u0130stanbul \u3053\u3093\u306b\u3061\u306f\"}"
                 "{\"Record\":\"event\",\"Dialect\":\"claude\",\"EventType\":\"assistant\",\"Payload\":{\"Chars\":17}}"
                 "{\"Record\":\"summary\",\"ParsedLines\":1,\"SkippedCount\":0}"
                 "{\"type\":\"session_meta\",\"payload\":{\"cwd\":\"/demo\"}}"
                 "{\"type\":\"response_item\",\"payload\":{\"type\":\"function_call\",\"name\":\"shell\",\"arguments\":\"{\\\"n\\\": 1e2, \\\"cmd\\\": \\\"p\\\\nwd\\\"}\"}}"
                 "{\"type\":\"user\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"Hello World\"}]}}"
                 "{\"uuid\":\"only\"}"
                 "broken Line"]
          displayed (mapcat (fn [line]
                              [(str/lower-case line)
                               (some-> (#'transcript/search-record "" line) str/lower-case)])
                            lines)
          ;; Every short part of a raw or displayed text, and some fixed needles.
          needles (into #{"null" "1000" "100" "e" "e+23" ":1" "[1,2]" "1,2" "codex" "event" "17 chars"
                          "parsed, 1" "skipped" "/" "\\" "\t" "\n" "\"" "\u3042" "abc" "\u03c3" "\u03b1\u03c2"
                          "i\u0307stanbul" "hello world" "a/b" "\"v\":null" "absent"}
                        (for [text (remove nil? displayed)
                              size [1 3]
                              start (range (inc (- (count text) size)))]
                          (subs text start (+ start size))))]
      (is (< 200 (count needles)))
      (is (empty? (for [line lines
                        needle needles
                        :when (not= (#'transcript/search-record needle line) (transcript/snippet needle line))]
                    [needle line])))
      (is (#'transcript/cannot-match? "absent" (last (butlast lines)))))))
