(ns conao3.ccboard.frontend.core-test
  (:require
   ["react-dom" :as dom]
   ["react-dom/client" :as client]
   [cljs.test :refer [async deftest is]]
   [conao3.ccboard.frontend.core :as frontend]
   [reagent.core :as r]))

(deftest message-error-boundary-test
  (let [container (.createElement js/document "div")
        root (client/createRoot container #js {:onCaughtError (fn [& _])})]
    (try
      (with-redefs [frontend/UnknownMessage (fn [_] (throw (js/Error. "bad message")))]
        (dom/flushSync
         (fn []
           (.render root
                    (r/as-element
                     [:<>
                      [frontend/SafeRenderMessage {:message {:typename "UnknownMessage"} :tool-results {}}]
                      [frontend/SafeRenderMessage {:message {:typename "BrokenMessage" :message-id "sibling"}
                                                   :tool-results {}}]]))))
        (is (.includes (.-textContent container) "Unable to render this message."))
        (is (.includes (.-textContent container) "sibling")))
      (finally (.unmount root)))))

(defn- wait-until [pred]
  (js/Promise.
   (fn [resolve! reject!]
     (letfn [(check [remaining]
               (cond
                 (pred) (resolve! true)
                 (zero? remaining) (reject! (js/Error. "Timed out waiting for transcript update"))
                 :else (js/setTimeout #(check (dec remaining)) 20)))]
       (check 150)))))

(deftest tail-and-search-jump-test
  (async done
    (let [container (.createElement js/document "div")
          root (client/createRoot container)
          original-query (.-query frontend/apollo-client)
          original-scroll (.-scrollIntoView js/Element.prototype)
          scrolled (atom nil)
          revision (atom "one")
          render! (fn [value]
                    (reset! revision value)
                    (dom/flushSync
                     #(.render root (r/as-element [:f> frontend/MessageList
                                                   {:session-id "demo" :revision value}]))))
          message (fn [id text]
                    {:node {:__typename "UserMessage" :id id :messageId "duplicate"
                            :userMessage {:content [{:type "text" :text text}]}}})
          requests (atom [])
          response (fn [^js opts]
                     (let [after (.. opts -variables -after)]
                       (swap! requests conj after)
                       (if (= frontend/search-query (.-query opts))
                         {:search [{:index 30 :messageId "hit" :snippet "exact record"}]}
                         {:revision @revision
                          :messages {:pageInfo {:hasNextPage false
                                               :startCursor (if after (js/btoa "cursor:25") (js/btoa "cursor:0"))}
                                     :edges (cond
                                              after (conj (mapv #(message (str "context" %) "other") (range 5))
                                                          (message "hit" "exact record"))
                                              (= "one" @revision) [(message "a" "partial")]
                                              :else [(message "a" "complete") (message "b" "appended")])}})))]
      (.appendChild js/document.body container)
      (set! (.-scrollIntoView js/Element.prototype) (fn [_] (this-as el (reset! scrolled (.-id el)))))
      (set! (.-query frontend/apollo-client)
            (fn [opts] (js/Promise.resolve (clj->js {:data {:node (response opts)}}))))
      (render! "one")
      (-> (wait-until #(.includes (.-textContent container) "partial"))
          (.then (fn []
                   (render! "two")
                   (wait-until #(.includes (.-textContent container) "appended"))))
          (.then (fn []
                   (is (= 1 (.-length (.querySelectorAll container "#a"))))
                   (is (= "complete" (.-textContent (.querySelector container "#a"))))
                   (let [input (.querySelector container "input")
                         setter (.-set (js/Object.getOwnPropertyDescriptor js/HTMLInputElement.prototype "value"))]
                     (.call setter input "exact")
                     (.dispatchEvent input (js/Event. "input" #js {:bubbles true})))
                   (wait-until #(.includes (.-textContent container) "#31"))))
          (.then (fn []
                   (.click (.querySelector container "button"))
                   (wait-until #(some? @scrolled))))
          (.then (fn []
                   (is (= "hit" @scrolled))
                   (is (= (js/btoa "cursor:24") (last @requests)))
                   (is (= "exact record" (.-textContent (.querySelector container "#hit mark"))))
                   (is (= 1 (.-length (.querySelectorAll container "mark"))))))
          (.catch (fn [e] (is (nil? e) (str e " " (.-textContent container)))))
          (.finally (fn []
                      (.unmount root)
                      (.remove container)
                      (set! (.-query frontend/apollo-client) original-query)
                      (set! (.-scrollIntoView js/Element.prototype) original-scroll)
                      (done)))))))


(deftest diff-no-newline-marker-test
  (let [container (.createElement js/document "div")
        root (client/createRoot container)
        patch [{:old-start 1 :new-start 1
                :lines [" a" "-b" "\\ No newline at end of file" "+c" "\\ No newline at end of file"]}]]
    (dom/flushSync
     #(.render root (r/as-element
                     [frontend/ContentBlock
                      {:block {:type "tool_use" :id "x" :name "Edit" :input "{}"}
                       :tool-results {"x" {:tool-use-result {:file-path "f" :structured-patch patch}}}}])))
    (is (= [["1" "1" " " "a"]
            ["2" "" "-" "b"]
            ["" "" " " "\\ No newline at end of file"]
            ["" "2" "+" "c"]
            ["" "" " " "\\ No newline at end of file"]]
           (mapv (fn [row] (mapv #(.-textContent %) (.querySelectorAll row "td")))
                 (.querySelectorAll container "tr"))))
    (.unmount root)))

(deftest browser-history-test
  (async done
    (let [original-path (.-pathname js/location)
          project (js/btoa "Project:p")
          session (js/btoa "Session:p/s")
          selection (fn [] [@frontend/selected-project-id @frontend/selected-session-id])
          expect! (fn [expected]
                    (.then (wait-until #(= expected (selection))) #(is (= expected (selection)))))]
      (.pushState js/history nil "" "/")
      (reset! frontend/url-initialized false)
      (#'frontend/init-url!)
      (.pushState js/history nil "" "/projects/p")
      (.pushState js/history nil "" "/projects/p/sessions/s")
      (.back js/history)
      (-> (expect! [project nil])
          (.then (fn [] (.back js/history) (expect! [nil nil])))
          (.then (fn [] (.go js/history 2) (expect! [project session])))
          (.catch (fn [e] (is (nil? e) (str e " " (pr-str (selection))))))
          (.finally (fn []
                      (reset! frontend/selected-project-id nil)
                      (reset! frontend/selected-session-id nil)
                      (.pushState js/history nil "" original-path)
                      (done)))))))
