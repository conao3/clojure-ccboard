(ns conao3.ccboard.backend.core-test
  (:require
   ["@apollo/server" :as apollo]
   ["express" :as express]
   ["node:fs" :as fs]
   ["node:os" :as os]
   ["node:path" :as path]
   [cljs.test :refer [async deftest is testing]]
   [conao3.ccboard.backend.core :as c.backend]
   [conao3.ccboard.lib :as c.lib]
   [conao3.ccboard.util :as c.util]))

(deftest sample-test
  (is (= 1 1)))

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
