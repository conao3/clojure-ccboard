(ns conao3.ccboard.util
  (:require
   [camel-snake-kebab.core :as csk]
   [camel-snake-kebab.extras :as cske]
   [clojure.string :as str]))

(defn clsx [& args]
  (->> args
       (mapcat (fn [arg]
                 (cond
                   (string? arg) [arg]
                   (map? arg) (mapcat (fn [[k v]]
                                        (when v
                                          (str/split (name k) #"\.")))
                                      arg)
                   (sequential? arg) (apply clsx arg)
                   :else nil)))
       (remove str/blank?)
       (str/join " ")))

(defn ->kebab-case-keyword-map [m]
  (cske/transform-keys csk/->kebab-case-keyword m))

(defn ->camelCaseKeywordMap [m]
  (cske/transform-keys csk/->camelCaseKeyword m))

(defn encode-id [node-type raw-id]
  (js/btoa (str node-type ":" raw-id)))

(defn- decode-base64 [value]
  (when (string? value)
    (try (js/atob value) (catch :default _ nil))))

(defn decode-id [id]
  (when-let [decoded (decode-base64 id)]
    (let [[node-type raw-id] (str/split decoded #":" 2)]
      (when (and (not-empty node-type) (not-empty raw-id))
        {:node-type node-type :raw-id raw-id}))))

(defn path->slug [p]
  (str/replace p "/" "-"))

(defn encode-cursor [idx]
  (js/btoa (str "cursor:" idx)))

(defn parse-index [value]
  (when (and (string? value) (re-matches #"[0-9]+" value))
    (let [idx (js/Number value)]
      (when (js/Number.isSafeInteger idx)
        idx))))

(defn decode-cursor [cursor]
  (when-let [decoded (decode-base64 cursor)]
    (when (str/starts-with? decoded "cursor:")
      (parse-index (subs decoded 7)))))

(defn find-cursor-idx [items cursor]
  (when cursor
    (->> items
         (keep-indexed (fn [idx item] (when (= (:id item) cursor) idx)))
         first)))

(defn paginate [all-items {:keys [first-n after-cursor last-n before-cursor]}]
  (let [all-items (vec all-items)
        after-idx (find-cursor-idx all-items after-cursor)
        before-idx (find-cursor-idx all-items before-cursor)
        filtered-items (cond
                         (and after-idx before-idx)
                         (subvec all-items (inc after-idx) (max (inc after-idx) before-idx))

                         after-idx
                         (subvec all-items (inc after-idx))

                         before-idx
                         (subvec all-items 0 before-idx)

                         :else
                         all-items)
        items (cond
                first-n (vec (take first-n filtered-items))
                last-n (vec (take-last last-n filtered-items))
                :else filtered-items)
        has-next-page (boolean (or (some? before-idx)
                                   (and first-n (> (count filtered-items) (count items)))))
        has-previous-page (boolean (or (some? after-idx)
                                       (and last-n (> (count filtered-items) (count items)))))]
    {:edges (mapv (fn [item] {:cursor (:id item) :node item}) items)
     :pageInfo {:hasNextPage has-next-page
                :hasPreviousPage has-previous-page
                :startCursor (some-> (first items) :id)
                :endCursor (some-> (last items) :id)}}))

(defn paginate-lazy [lines parse-fn {:keys [first-n after-cursor last-n before-cursor]}]
  (let [total-count (count lines)
        after-idx (decode-cursor after-cursor)
        before-idx (decode-cursor before-cursor)
        start-idx (if after-idx (min (inc after-idx) total-count) 0)
        end-idx (if before-idx (max start-idx (min before-idx total-count)) total-count)
        filtered-count (- end-idx start-idx)
        [take-start take-count] (cond
                                  first-n [start-idx (min (max 0 first-n) filtered-count)]
                                  last-n [(max start-idx (- end-idx (max 0 last-n)))
                                          (min (max 0 last-n) filtered-count)]
                                  :else [start-idx filtered-count])
        items (->> (subvec (vec lines) take-start (+ take-start take-count))
                   (map-indexed (fn [relative-idx line]
                                  (parse-fn (+ take-start relative-idx) line)))
                   vec)
        has-next-page (< (+ take-start take-count) total-count)
        has-previous-page (> take-start 0)]
    {:edges (map-indexed (fn [relative-idx item]
                           {:cursor (encode-cursor (+ take-start relative-idx))
                            :node item})
                         items)
     :pageInfo {:hasNextPage has-next-page
                :hasPreviousPage has-previous-page
                :startCursor (when (seq items) (encode-cursor take-start))
                :endCursor (when (seq items) (encode-cursor (+ take-start (dec (count items)))))}}))
