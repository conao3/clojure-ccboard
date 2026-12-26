(ns conao3.ccboard.frontend.core-test
  (:require
   ["react-dom" :as dom]
   ["react-dom/client" :as client]
   [cljs.test :refer [deftest is]]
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
