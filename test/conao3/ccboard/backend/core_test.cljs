(ns conao3.ccboard.backend.core-test
  (:require
   [cljs.test :refer [deftest is testing]]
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
