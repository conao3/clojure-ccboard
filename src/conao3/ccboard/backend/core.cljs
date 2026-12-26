(ns conao3.ccboard.backend.core
  (:require
   ["@apollo/server" :as apollo]
   ["@apollo/server/plugin/disabled" :as apollo.plugin.disabled]
   ["@apollo/server/plugin/landingPage/default" :as apollo.landing]
   ["@as-integrations/express5" :as apollo.express]
   ["express" :as express]
   ["node:fs" :as fs]
   ["node:net" :as net]
   ["node:os" :as os]
   ["node:path" :as path]
   [camel-snake-kebab.core :as csk]
   [clojure.string :as str]
   [conao3.ccboard.backend.transcript :as transcript]
   [conao3.ccboard.lib :as c.lib]
   [conao3.ccboard.util :as c.util]
   [schema.core :as s]
   [shadow.resource :as shadow.resource]))

(defonce server-state (atom nil))

(when goog.DEBUG
  (s/set-fn-validation! true))

(defn ^:private stringify [x]
  ;; The name of a keyword omits the part of a key before a slash.
  (js/JSON.stringify (clj->js x :keyword-fn #(subs (str %) 1))))

(defn ^:private projects-dir []
  (.join path (.homedir os) ".claude" "projects"))

(defn- missing-file? [^js error]
  (contains? #{"ENOENT" "ENOTDIR" "EISDIR"} (.-code error)))

(defn ^:private read-claude-json []
  (let [claude-json-path (.join path (.homedir os) ".claude.json")]
    (try
      (-> (.readFileSync fs claude-json-path "utf-8")
          (js/JSON.parse)
          (js->clj :keywordize-keys true))
      (catch :default e
        ;; The other sources stay usable, so report the failure and go on.
        (when-not (= "ENOENT" (.-code e))
          (js/console.error (str "Cannot read " claude-json-path ": " (.-message e))))
        {:projects {}}))))

(defn- sources []
  (let [home (.homedir os)
        codex (or (not-empty js/process.env.CODEX_HOME) (.join path home ".codex"))
        state (or (not-empty js/process.env.XDG_STATE_HOME) (.join path home ".local" "state"))
        runtime (or (not-empty js/process.env.XDG_RUNTIME_DIR) state)]
    {"@codex" ["Codex" (.join path codex "sessions")]
     "@cagent" ["cagent" (or (not-empty js/process.env.CAGENT_SESSION_DIR)
                             (.join path runtime "cagent" "session"))]
     "@inspect" ["inspect-jsonl" (or (not-empty js/process.env.CCBOARD_INSPECT_DIR)
                                     (.join path home ".inspect-jsonl" "sessions"))]}))

(defn- transcript-file? [file]
  (and file (or (str/ends-with? file ".jsonl") (str/ends-with? file ".ndjson"))))

(defn- claude-session-id
  "Session ID of a file name without its extension. IDs are Base64 of Latin-1
  text, so only a name with other characters is percent-encoded."
  [file-name]
  (if (re-find #"[^\u0000-\u00ff]" file-name)
    (js/encodeURIComponent file-name)
    file-name))

(defn- claude-session-path [project-id session-id]
  (let [file #(.join path (projects-dir) project-id (str % ".jsonl"))
        literal (file session-id)]
    ;; A literal name wins, so a file name that contains a percent sign keeps its ID.
    (if (.existsSync fs literal)
      literal
      (let [decoded (try (js/decodeURIComponent session-id) (catch :default _ nil))]
        (if (c.util/path-segment? decoded)
          (file decoded)
          literal)))))

(defn- session-path [project-id session-id]
  (if-let [[_ root] (get (sources) project-id)]
    ;; Nested source paths use a single URL segment. Validate each decoded
    ;; component, including direct node lookups that bypass discovery.
    (let [relative (try (js/decodeURIComponent session-id) (catch :default _ nil))
          parts (when (transcript-file? relative) (str/split relative #"/" -1))]
      (when (and (seq parts) (every? c.util/path-segment? parts))
        (reduce (fn [dir part]
                  (let [entry (.join path dir part)]
                    (if (.isSymbolicLink (.lstatSync fs entry))
                      (reduced nil)
                      entry)))
                root parts)))
    (claude-session-path project-id session-id)))

(defn- read-session [project-id session-id]
  (try
    (when-let [file (session-path project-id session-id)]
      (let [stat (.statSync fs file)]
        (when (.isFile stat)
          (assoc (c.lib/make-session project-id session-id (.toISOString (.-birthtime stat)))
                 :revision (str (.-ino stat) ":" (.-size stat) ":" (.-mtimeMs stat))))))
    (catch :default e
      (when-not (missing-file? e)
        (throw e)))))

(defn- list-sessions [project-id]
  (let [[_ root] (get (sources) project-id)
        dir (or root (.join path (projects-dir) project-id))
        files (try (.readdirSync fs dir #js {:recursive (boolean root)})
                   (catch :default _ #js []))]
    (->> files
         (filter (if root transcript-file?
                     #(and (str/ends-with? % ".jsonl") (not (str/starts-with? % "agent-")))))
         (keep (fn [file]
                 (read-session project-id (if root
                                            (js/encodeURIComponent (str/replace file path/sep "/"))
                                            (claude-session-id (subs file 0 (- (count file) 6)))))))
         (sort-by (juxt :createdAt :sessionId))
         reverse
         vec)))

(defn- list-projects []
  (let [extra (for [[id [label root]] (sources)
                    :when (.existsSync fs root)]
                {:typename "Project" :projectId id :name label
                 :id (c.util/encode-id "Project" id)})]
    (into (vec extra) (c.lib/claude-json->projects (read-claude-json)))))

(defn ^:private parse-message-line [project-id session-id idx line]
  (try
    (let [parsed-data (transcript/normalize (js->clj (js/JSON.parse line) :keywordize-keys true))
          message-id (or (some #(when (string? %) %) [(:uuid parsed-data) (:messageId parsed-data)])
                         (str idx))]
      (c.lib/parse-message parsed-data project-id session-id message-id idx line stringify))
    (catch :default _e
      (c.lib/parse-broken-message project-id session-id idx line))))

(defn ^:private read-lines-paginated [file-path {:keys [first-n after-cursor last-n before-cursor needle]}]
  (let [after-idx (c.util/decode-cursor after-cursor)
        before-idx (c.util/decode-cursor before-cursor)
        backward? (and (nil? first-n) (some? last-n))
        limit (max 0 (or first-n last-n 20))]
    (js/Promise.
     (fn [resolve-fn reject]
       (let [idx (atom 0)
             rows (atom [])
             next-slot (atom 0)
             has-previous? (atom false)
             has-next? (atom false)
             stopped? (atom false)
             stream (.createReadStream fs file-path #js {:encoding "utf-8"})
             carry (atom "")
             stop! (fn []
                     (reset! stopped? true)
                     (.destroy stream))
             read-line!
             (fn [line]
               ;; Count only nonempty records, including malformed JSON, so
               ;; connection cursors and message IDs address the same records.
               (when (and (not @stopped?) (not= "" line))
                 (let [i @idx]
                   (swap! idx inc)
                   (cond
                     needle
                     (when-let [snippet (transcript/snippet needle line)]
                       (swap! rows conj [i snippet]))

                     (and after-idx (<= i after-idx))
                     (reset! has-previous? true)

                     (and before-idx (>= i before-idx))
                     (do (reset! has-next? true) (stop!))

                     (< (count @rows) limit)
                     (swap! rows conj [i line])

                     backward?
                     (do
                       (reset! has-previous? true)
                       ;; Keep only the requested tail, even for large transcripts.
                       (when (pos? limit)
                         (swap! rows assoc @next-slot [i line])
                         (swap! next-slot #(mod (inc %) limit))))

                     :else
                     (do (reset! has-next? true) (stop!))))))]
         (.on stream "data"
              (fn [text]
                (let [[lines next-carry] (c.util/split-lines-chunk @carry text)]
                  (reset! carry next-carry)
                  (run! read-line! lines))))
         (.on stream "end" #(read-line! (c.util/strip-cr @carry)))
         (.on stream "error"
              (fn [e]
                (when-not (missing-file? e)
                  (reject e))))
         (.on stream "close"
              (fn []
                (let [slot @next-slot
                      ordered (if (pos? slot)
                                (into (subvec @rows slot) (subvec @rows 0 slot))
                                @rows)]
                  (resolve-fn {:rows ordered
                               :has-next? @has-next?
                               :has-previous? @has-previous?})))))))))

(defn ^:private js-args->pagination-args [^js args]
  {:first-n (.-first args)
   :after-cursor (.-after args)
   :last-n (.-last args)
   :before-cursor (.-before args)})

(defn- read-message [project-id session-id idx]
  (let [args {:first-n 1
              :after-cursor (when (pos? idx) (c.util/encode-cursor (dec idx)))}]
    (when (read-session project-id session-id)
      (-> (read-lines-paginated (session-path project-id session-id) args)
          (.then (fn [{:keys [rows]}]
                   (when-let [[_ line] (first rows)]
                     (parse-message-line project-id session-id idx line))))))))

(defn ^:private node-resolver [^js args]
  (let [{:keys [node-type raw-id]} (c.util/decode-id (.-id args))]
    (case node-type
      "Project" (c.lib/find-project-by-id (list-projects) raw-id)
      "Session" (let [[project-id session-id :as parts] (str/split raw-id #"/" -1)]
                  (when (and (= 2 (count parts)) (every? c.util/path-segment? parts))
                    (read-session project-id session-id)))
      "Message" (let [[project-id session-id idx-str :as parts] (str/split raw-id #"/" -1)]
                  (when (and (= 3 (count parts)) (c.util/path-segment? project-id) (c.util/path-segment? session-id))
                    (when-let [idx (c.util/parse-index idx-str)]
                      (read-message project-id session-id idx))))
      nil)))

(defn- node->js [node]
  (-> node c.util/->camelCaseKeywordMap clj->js))

(defn- messages-page [project-id session-id {:keys [rows has-next? has-previous?]}]
  {:edges (mapv (fn [[idx line]]
                  {:cursor (c.util/encode-cursor idx)
                   :node (parse-message-line project-id session-id idx line)})
                rows)
   :pageInfo {:hasNextPage has-next?
              :hasPreviousPage has-previous?
              :startCursor (some-> rows first first c.util/encode-cursor)
              :endCursor (some-> rows peek first c.util/encode-cursor)}})

(defn ^:private camel-case-key-resolvers [fields]
  (->> fields
       (map (fn [field] [field (fn [obj] (aget obj (csk/->camelCaseString field)))]))
       (into {})))

(defn- search-messages [parent ^js args]
  (let [project-id (aget parent "projectId")
        session-id (aget parent "sessionId")
        needle (str/lower-case (str/trim (.-text args)))]
    (if (empty? needle)
      #js []
      (-> (read-lines-paginated (session-path project-id session-id) {:needle needle})
          (.then (fn [{:keys [rows]}]
                   (into-array
                    (map (fn [[idx snippet]]
                           #js {:messageId (c.util/encode-id "Message" (str project-id "/" session-id "/" idx))
                                :index idx :snippet snippet})
                         rows))))))))

(def resolvers
  {"Query" {"hello" (fn [] "Hello from Apollo Server!")
            "projects" (fn [_ ^js args]
                         (-> (list-projects)
                             (c.util/paginate (js-args->pagination-args args))
                             c.util/->camelCaseKeywordMap
                             clj->js))
            "node" (fn [_ args]
                     (let [node (node-resolver args)]
                       (if (instance? js/Promise node)
                         (.then node node->js)
                         (node->js node))))}
   "Node" {"__resolveType" (fn [obj] (aget obj "typename"))}
   "Project" {"sessions"
              (fn [parent ^js args]
                (-> (list-sessions (aget parent "projectId"))
                    (c.util/paginate (js-args->pagination-args args))
                    c.util/->camelCaseKeywordMap
                    clj->js))}
   "Session" {"search" search-messages
              "messages"
              (fn [parent args]
                (let [project-id (aget parent "projectId")
                      session-id (aget parent "sessionId")]
                  (-> (read-lines-paginated (session-path project-id session-id)
                                            (js-args->pagination-args args))
                      (.then #(node->js (messages-page project-id session-id %))))))}
   "Message" {"__resolveType" (fn [obj] (aget obj "typename"))}
   "UserMessageContent" (camel-case-key-resolvers ["tool_use_id"])
   "AssistantMessageContent" (camel-case-key-resolvers ["tool_use_id"])
   "AssistantMessageMessage" (camel-case-key-resolvers ["stop_reason" "stop_sequence"])
   "AssistantMessageUsage" (camel-case-key-resolvers ["input_tokens"
                                                      "cache_creation_input_tokens"
                                                      "cache_read_input_tokens"
                                                      "cache_creation"
                                                      "output_tokens"
                                                      "service_tier"])
   "CacheCreation" (camel-case-key-resolvers ["ephemeral_5m_input_tokens" "ephemeral_1h_input_tokens"])})

(defn spa-fallback-handler [public-dir]
  (fn [_req ^js res]
    (.sendFile res "index.html" #js {:root public-dir})))

(defn ^:private get-public-dir []
  ;; In release mode, static files are at ../public relative to this script
  (.join path js/__dirname ".." "public"))

(defn- parse-origin [value]
  (when (and value (re-matches #"https?://[^/?#@\\\s]+" (str/lower-case value)))
    (try (js/URL. value)
         (catch :default _ nil))))

(defn- trusted-host?
  "DNS rebinding needs a DNS name in Host, so accept only IP addresses,
  localhost and the names that the user allowed."
  [allowed-names host]
  (when-let [hostname (some->> host (str "http://") parse-origin .-hostname)]
    (or (= "localhost" hostname)
        (pos? (.isIP net (str/replace hostname #"[\[\]]" "")))
        (contains? allowed-names hostname))))

(defn origin-middleware [debug? allowed-origins]
  (let [urls (keep #(parse-origin (str/trim %)) (str/split (or allowed-origins "") #","))
        allowed (into #{} (map #(.-origin ^js %)) urls)
        allowed-names (into #{} (map #(.-hostname ^js %)) urls)]
    (fn [^js req ^js res next-handler]
      (.vary res "Origin")
      (if-not (trusted-host? allowed-names (.get req "Host"))
        (.sendStatus res 403)
        (if-some [origin (.get req "Origin")]
          (let [^js url (parse-origin origin)
                matches? (fn [host]
                           (and host (= (.-host url)
                                        (some-> (str (.-protocol url) "//" host) parse-origin .-host))))]
            (if (and url (or (matches? (.get req "Host"))
                             (matches? (some-> (.get req "X-Forwarded-Host") (str/split #",") first str/trim))
                             (and debug? (#{"localhost" "127.0.0.1"} (.-hostname url)))
                             (contains? allowed (.-origin url))))
              (do
                (.set res "Access-Control-Allow-Origin" origin)
                (if (= "OPTIONS" (.-method req))
                  (do
                    (.set res "Access-Control-Allow-Methods" "GET, POST, OPTIONS")
                    (.vary res "Access-Control-Request-Headers")
                    (when-let [headers (.get req "Access-Control-Request-Headers")]
                      (.set res "Access-Control-Allow-Headers" headers))
                    (.sendStatus res 204))
                  (next-handler)))
              (.sendStatus res 403)))
          (next-handler))))))

(defn bind-host [host]
  (or (not-empty host) "127.0.0.1"))

(s/defn start-server :- (s/eq nil)
  []
  (let [type-defs (shadow.resource/inline "schema.graphql")
        api-server (apollo/ApolloServer. (clj->js {:typeDefs type-defs
                                                   :resolvers resolvers
                                                   :plugins [(apollo.plugin.disabled/ApolloServerPluginLandingPageDisabled)]}))
        admin-server (apollo/ApolloServer. (clj->js {:typeDefs type-defs
                                                     :resolvers resolvers
                                                     :plugins [(apollo.landing/ApolloServerPluginLandingPageLocalDefault)]}))
        app (express)
        check-origin (origin-middleware goog.DEBUG js/process.env.CCBOARD_ALLOWED_ORIGINS)
        port (if goog.DEBUG 4000 3000)]
    (-> (js/Promise.all #js [(.start api-server) (when goog.DEBUG (.start admin-server))])
        (.then (fn []
                 (.use app "/api/graphql" check-origin (express/json) (apollo.express/expressMiddleware api-server))
                 (when goog.DEBUG
                   (.use app "/admin/apollo" check-origin (express/json) (apollo.express/expressMiddleware admin-server)))
                 ;; In release mode, serve static files
                 (when-not goog.DEBUG
                   (let [public-dir (get-public-dir)]
                     (.use app (express/static public-dir))
                     ;; Serve index.html for all non-API routes (SPA support)
                     ;; Express 5 requires named wildcard parameter
                     (.get app "{*path}" (spa-fallback-handler public-dir))))
                 (let [server (.listen app port (bind-host js/process.env.HOST))]
                   (reset! server-state {:server server :api-server api-server :admin-server admin-server})
                   (if goog.DEBUG
                     (do
                       (println "Server ready at http://localhost:4000/api/graphql")
                       (println "Apollo Sandbox at http://localhost:4000/admin/apollo"))
                     (println (str "ccboard running at http://localhost:" port)))
                   nil)))))
  nil)

(s/defn stop-server :- js/Promise
  []
  (if-let [{:keys [server api-server admin-server]} @server-state]
    (-> (js/Promise.all #js [(.stop api-server) (when admin-server (.stop admin-server))])
        (.then (fn []
                 (.close server)
                 (reset! server-state nil)
                 (println "Server stopped")
                 nil)))
    (js/Promise.resolve nil)))

(s/defn reload :- (s/eq nil)
  {:dev/after-load true}
  []
  (println "Reloading server...")
  (-> (stop-server)
      (.then start-server))
  nil)

(s/defn main :- (s/eq nil)
  [& _args :- [s/Any]]
  (start-server)
  nil)
