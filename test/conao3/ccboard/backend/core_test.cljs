(ns conao3.ccboard.backend.core-test
  (:require
   [cljs.test :refer [deftest is testing]]
   [conao3.ccboard.backend.core :as c.backend]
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
