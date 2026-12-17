(ns unanswered-email-follow-up.plugin.cli
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
            [unanswered-email-follow-up.logic.backfill :as backfill]
            [unanswered-email-follow-up.logic.follow-up :as follow-up]
            [unanswered-email-follow-up.logic.mail :as mail-content]
            [unanswered-email-follow-up.logic.report :as report]
            [unanswered-email-follow-up.logic.schedule :as schedule]
            [unanswered-email-follow-up.plugin.config :as config]
            [unanswered-email-follow-up.plugin.follow-up-store :as store]
            [unanswered-email-follow-up.plugin.mail-provider :as mail]
            [tick.core :as t])
  (:import [java.util UUID]))

(defn- runtime-options
  "Merge explicit exec overrides into the loaded runtime configuration."
  [settings options]
  (merge {:providers "providers.edn"}
         (select-keys settings [:messages-dir :state-file :unanswered-after-days
                                :backfill-file :backfill-chunk-size :incremental-overlap-days])
         (select-keys options [:messages-dir :providers :at :report-id :provider-id :collection-id :errors :messages-file])))

(defn- current-instant!
  "Use the requested instant or read the current clock once."
  [options]
  (or (:at options) (str (t/instant))))

(defn- print-edn!
  "Print one machine-readable EDN value to standard output."
  [value]
  (println (pr-str value)))

(defn- collection-directory
  "Return the isolated staging directory for one collection generation."
  [options collection-id]
  (str (:messages-dir options) "/" collection-id))

(defn- sha256-hex
  "Return a stable opaque SHA-256 identifier for a deterministic text value."
  [value]
  (let [digest (java.security.MessageDigest/getInstance "SHA-256")
        bytes (.digest digest (.getBytes value java.nio.charset.StandardCharsets/UTF_8))]
    (apply str (map #(format "%02x" (bit-and % 0xff)) bytes))))

(defn- mailbox-fingerprint
  "Fingerprint the chosen descriptor keys, query terms, and normalized own addresses."
  [provider-config descriptor-keys]
  (sha256-hex
   (pr-str {:providers (mapv #(select-keys % descriptor-keys)
                             (sort-by (juxt #(str (:id %)) #(str (:mailbox %)) #(str (:type %)))
                                      (:providers provider-config)))
            :query-terms (vec (or (:query-terms provider-config) []))
            :own-addresses (->> (:own-addresses provider-config)
                                (map #(str/lower-case (str/trim %)))
                                distinct
                                sort
                                vec)})))

(defn provider-fingerprint
  "Fingerprint provider mailboxes, query terms, and normalized own addresses."
  [provider-config]
  (mailbox-fingerprint provider-config [:id :mailbox]))

(defn legacy-provider-fingerprint
  "Fingerprint the same mailboxes as the former command-provider descriptors did."
  [provider-config]
  (mailbox-fingerprint (update provider-config :providers
                               (partial mapv #(assoc % :type :command)))
                       [:id :mailbox :type]))

(defn- cursor-state!
  "Read stored cursors, adopting a legacy command-provider fingerprint once."
  [backfill-file provider-config]
  (backfill/adopt-legacy-fingerprint (store/read-state! backfill-file)
                                     (provider-fingerprint provider-config)
                                     (legacy-provider-fingerprint provider-config)))

(defn- backfill-complete?
  "Return true when the current fingerprint has only completed command mailboxes."
  [cursor-state provider-config]
  (let [provider-descriptors (:providers provider-config)
        fingerprint (provider-fingerprint provider-config)]
    (and (= fingerprint (:fingerprint cursor-state))
         (seq provider-descriptors)
         (every? #(= :command (:type %)) provider-descriptors)
         (every? (fn [{:keys [id mailbox]}]
                   (true? (get-in cursor-state [:cursors [id mailbox] :complete?])))
                 provider-descriptors))))

(defn- persistent-backfill-collection?
  "Return true when the current fingerprint owns the completed persistent history."
  [cursor-state provider-config collection-id]
  (and collection-id
       (= collection-id (:collection-id cursor-state))
       (backfill-complete? cursor-state provider-config)))

(declare append-new-messages!)

(defn- validate-own-addresses!
  "Reject provider configurations without a nonblank own address."
  [provider-config providers-file]
  (when (not-any? #(and (string? %) (not (str/blank? %)))
                  (:own-addresses provider-config))
    (throw (ex-info "Configure own-addresses before fetching follow-up mail"
                    {:providers-file providers-file}))))

(defn- validate-providers!
  "Require supported provider types and globally unique provider IDs."
  [provider-config providers-file]
  (let [providers (:providers provider-config)]
    (when (empty? providers)
      (throw (ex-info "Configure at least one provider before fetching or scanning"
                      {:providers-file providers-file})))
    (doseq [provider providers]
      (when-not (contains? #{:command :mcp} (:type provider))
        (throw (ex-info "Unknown provider type"
                        {:type (:type provider) :providers-file providers-file}))))
    (doseq [[provider-id descriptors] (group-by :id providers)
            :when (< 1 (count descriptors))]
      (throw (ex-info "Duplicate provider ID"
                      {:provider-id provider-id :providers-file providers-file})))))

(defn- fetch-mail!
  "Stage a fresh collection with durable coverage and generation identity."
  [options]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (let [provider-config (store/read-edn! (:providers options))]
        (validate-own-addresses! provider-config (:providers options))
        (validate-providers! provider-config (:providers options))
        (let [cursor-state (when (:backfill-file options)
                             (cursor-state! (:backfill-file options) provider-config))
              persistent? (persistent-backfill-collection? cursor-state provider-config
                                                           (:collection-id cursor-state))
              collection-id (if persistent? (:collection-id cursor-state) (str (UUID/randomUUID)))
              search-query (cond-> (select-keys provider-config [:lookback-days :query-terms :own-addresses])
                             persistent? (assoc :lookback-days
                                                (or (:incremental-overlap-days options)
                                                    (:lookback-days provider-config))
                                                :sort-order "newest-first"))
              providers (mapv (fn [descriptor]
                                (cond-> descriptor
                                  persistent? (assoc :incremental-cursor
                                                     (get-in cursor-state [:cursors [(:id descriptor) (:mailbox descriptor)]]))))
                              (mail/command-providers! (:providers provider-config)))
              raw-collected (mail/collect-mail! providers search-query)
              continuation-gaps
              (when persistent?
                (into []
                      (keep (fn [descriptor]
                              (let [cursor-key [(:id descriptor) (:mailbox descriptor)]
                                    cursor (get-in cursor-state [:cursors cursor-key])
                                    metadata (get-in raw-collected [:search-metadata cursor-key])
                                    provider-messages (filter #(and (= (:id descriptor) (:provider %))
                                                                    (= (:mailbox descriptor) (:mailbox %)))
                                                              (:messages raw-collected))
                                    provider-errors (filter #(= (:id descriptor) (:provider %))
                                                            (:errors raw-collected))
                                    capped? (some #(contains? #{"incremental pagination cap reached"
                                                                "pagination cap reached"
                                                                "Provider pagination page cap reached"}
                                                              (:error %))
                                                  provider-errors)
                                    continuation? (or (some-> (:incremental-continuation-message-id cursor)
                                                              str str/trim not-empty)
                                                      (some #(and (string? (:message-id %))
                                                                  (not (str/blank? (:message-id %)))
                                                                  (:sent-at %))
                                                            provider-messages))]
                                (when (and capped? (:next-page metadata)
                                           (false? (:page-complete? metadata)) (not continuation?))
                                  {:provider (:id descriptor)
                                   :error "Incremental capped page cannot advance RFC continuation"}))))
                      (:providers provider-config)))
              collected (update raw-collected :errors #(vec (concat % continuation-gaps)))
              mcp-providers (mapv :id (filter #(= :mcp (:type %)) (:providers provider-config)))
              coverage-errors (vec (concat (:errors collected)
                                           (map (fn [provider-id]
                                                  {:provider provider-id
                                                   :error "MCP coverage acknowledgement required"})
                                                mcp-providers)))
              fetched-at (current-instant! options)
              messages-written (volatile! nil)
              staging-errors (if (seq coverage-errors)
                               coverage-errors
                               [{:provider :collection :error "Collection staging in progress"}])]
          (store/save-state! (:state-file options)
                             (assoc (store/read-state! (:state-file options))
                                    :coverage {:complete? false :errors staging-errors
                                               :pending-providers mcp-providers
                                               :provider-fingerprint (provider-fingerprint provider-config)
                                               :collection-id collection-id :consumed? false
                                               :fetched-at fetched-at}))
          (if persistent?
            (vreset! messages-written (append-new-messages! options collection-id (:messages collected)))
            (do
              (store/write-messages! (collection-directory options collection-id) (:messages collected))
              (vreset! messages-written (count (:messages collected)))))
          (when-not persistent?
            (store/reclaim-collections! (:messages-dir options) collection-id false))
          (store/save-state! (:state-file options)
                             (assoc (store/read-state! (:state-file options))
                                    :coverage {:complete? (empty? coverage-errors)
                                               :errors coverage-errors
                                               :pending-providers mcp-providers
                                               :provider-fingerprint (provider-fingerprint provider-config)
                                               :collection-id collection-id :consumed? false
                                               :fetched-at fetched-at}))
          (when persistent?
            (store/save-state!
             (:backfill-file options)
             (update cursor-state :cursors
                     (fn [cursors]
                       (into {}
                             (map (fn [[cursor-key cursor]]
                                    (let [provider-messages (filter #(and (= (first cursor-key) (:provider %))
                                                                          (= (second cursor-key) (:mailbox %)))
                                                                    (:messages collected))
                                          checkpoint-errors (filter #(= (first cursor-key) (:provider %))
                                                                    (:errors collected))
                                          token-rejected? (and (not (str/blank? (str (:next-page cursor))))
                                                               (some #(and (= :search (:phase %))
                                                                           (true? (:page-token-rejected? %)))
                                                                     checkpoint-errors))
                                          cursor-for-checkpoint (if token-rejected?
                                                                  (backfill/initial-cursor)
                                                                  cursor)]
                                      [cursor-key
                                       (backfill/advance-incremental
                                        cursor-for-checkpoint provider-messages checkpoint-errors fetched-at
                                        (select-keys (get-in collected [:search-metadata cursor-key])
                                                     [:next-page :page-complete?]))]))
                                  cursors))))))
          (print-edn! {:messages-written @messages-written
                       :errors (mapv #(select-keys % [:provider :error]) coverage-errors)
                       :mcp-providers mcp-providers
                       :collection-id collection-id}))))))

(defn- message-identity
  "Identify one normalized message within its provider and mailbox."
  [message]
  (if (and (string? (:message-id message)) (not (str/blank? (:message-id message))))
    [:rfc (name (:provider message)) (:mailbox message) (:message-id message)]
    [(name (:provider message)) (:mailbox message)
     (:envelope-id message) (:message-id message)
     (:thread-id message) (:sent-at message) (:subject message)]))

(defn- new-message-batch
  "Keep messages absent from a running identity set, including earlier batch entries."
  [existing-identities messages]
  (second
   (reduce (fn [[seen accepted] message]
             (let [identity (message-identity message)]
               (if (contains? seen identity)
                 [seen accepted]
                 [(conj seen identity) (conj accepted message)])))
           [existing-identities []]
           messages)))

(defn- append-new-messages!
  "Append only messages not already present in a backfill collection."
  [options collection-id messages]
  (let [directory (collection-directory options collection-id)
        existing (set (map message-identity (store/read-messages! directory)))
        new-messages (new-message-batch existing messages)]
    (store/append-messages! directory new-messages)
    (count new-messages)))

(defn- backfill-query
  "Build one bounded oldest-first query from a provider cursor."
  [options provider-config cursor]
  {:query-terms (:query-terms provider-config)
   :sort-order "oldest-first"
   :own-addresses (:own-addresses provider-config)
   :resume-after-message-id (when-not (and (:next-page cursor) (:page-complete? cursor))
                              (:last-message-id cursor))
   :page (:next-page cursor)
   :max-envelopes (or (:backfill-chunk-size options) 200)})

(defn- provider-backfill!
  "Stage one provider chunk and advance only when every read succeeds."
  [options provider-config collection-id descriptor]
  (let [cursor-key [(:id descriptor) (:mailbox descriptor)]
        cursor (get-in options [:cursor-state :cursors cursor-key]
                       (backfill/initial-cursor))]
    (if (:complete? cursor)
      {:cursor-key cursor-key :cursor cursor :messages-staged 0 :errors []}
      (let [collected (mail/collect-mail! [descriptor]
                                          (backfill-query options provider-config cursor))
            capped? (some #(contains? #{"pagination cap reached" "Provider pagination page cap reached"}
                                      (:error %))
                          (:errors collected))
            unexpected-errors (vec (remove #(contains? #{"pagination cap reached" "Provider pagination page cap reached"}
                                                       (:error %))
                                           (:errors collected)))
            anchor-present? (some #(and (string? (:message-id %))
                                        (not (str/blank? (:message-id %)))
                                        (:sent-at %))
                                  (:messages collected))
            page-token-failed? (and (not (str/blank? (str (:next-page cursor))))
                                    (some #(= :search (:phase %)) unexpected-errors))
            blank-page-token? (and (contains? cursor :next-page)
                                   (str/blank? (str (:next-page cursor))))
            cursor-for-advance (cond
                                 page-token-failed? (backfill/initial-cursor)
                                 blank-page-token? (dissoc cursor :next-page :page-complete?)
                                 :else cursor)
            zero-after-filter? (and capped?
                                    (empty? (:messages collected))
                                    (or (nil? (:last-message-id cursor))
                                        (true? (:anchor-found? collected)))
                                    (not (str/blank? (str (:next-page collected)))))
            coverage-errors (cond-> unexpected-errors
                              page-token-failed?
                              (conj {:provider (:id descriptor)
                                     :error "Provider page token failed; falling back to page one"})
                              blank-page-token?
                              (conj {:provider (:id descriptor)
                                     :error "Blank provider page token; recovered at page one"})
                              (and capped? (not anchor-present?) (not zero-after-filter?))
                              (conj {:provider (:id descriptor)
                                     :error "Backfill capped chunk cannot advance RFC anchor"}))
            staged (append-new-messages! options collection-id (:messages collected))
            next-cursor (backfill/advance-cursor
                         cursor-for-advance (:messages collected)
                         {:history-exhausted? (true? (:history-exhausted? collected))
                          :next-page (:next-page collected)
                          :page-complete? (:page-complete? collected)
                          :errors coverage-errors
                          :updated-at (current-instant! options)})]
        {:cursor-key cursor-key
         :cursor next-cursor
         :messages-staged staged
         :advanced? (not= cursor next-cursor)
         :errors coverage-errors}))))

(defn- backfill-mail!
  "Process bounded provider chunks and atomically persist cursor coverage."
  [options]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (store/with-state-lock!
        (:backfill-file options)
        (fn []
          (let [provider-config (store/read-edn! (:providers options))
                _ (do
                    (validate-own-addresses! provider-config (:providers options))
                    (validate-providers! provider-config (:providers options)))
                fingerprint (provider-fingerprint provider-config)
                cursor-state (let [stored-state (cursor-state! (:backfill-file options) provider-config)]
                               (if (= fingerprint (:fingerprint stored-state))
                                 (assoc stored-state :fingerprint fingerprint)
                                 {:version 1 :fingerprint fingerprint
                                  :collection-id (str "backfill-" fingerprint)
                                  :cursors {}}))
                collection-id (or (:collection-id cursor-state) (str "backfill-" fingerprint))
                providers (mail/command-providers! (:providers provider-config))
                worker-options (assoc options :cursor-state cursor-state)]
            (when (and (seq providers)
                       (some #(= :mcp (:type %)) (:providers provider-config)))
              (throw (ex-info "Backfill does not support mixed command and MCP providers; use fetch and stage"
                              {:providers-file (:providers options)})))
            (when (empty? providers)
              (throw (ex-info "Backfill requires command providers; MCP providers use fetch and stage"
                              {:providers-file (:providers options)})))
            (let [results (mapv #(provider-backfill! worker-options provider-config collection-id %)
                                providers)
                  cursors (into {} (map (juxt :cursor-key :cursor) results))
                  next-cursor-state (assoc cursor-state
                                           :version 1
                                           :collection-id collection-id
                                           :cursors (merge (:cursors cursor-state) cursors))
                  unexpected-errors (vec (mapcat :errors results))
                  complete? (and (backfill-complete? next-cursor-state provider-config)
                                 (empty? unexpected-errors))
                  coverage-errors (if complete?
                                    []
                                    (if (seq unexpected-errors)
                                      unexpected-errors
                                      [{:provider :backfill :error "Backfill in progress"}]))
                  fetched-at (current-instant! options)
                  coverage {:complete? complete?
                            :errors coverage-errors
                            :pending-providers []
                            :provider-fingerprint fingerprint
                            :collection-id collection-id
                            :consumed? false
                            :fetched-at fetched-at}]
              (store/save-state! (:backfill-file options) next-cursor-state)
              (store/save-state! (:state-file options)
                                 (assoc (store/read-state! (:state-file options)) :coverage coverage))
              (print-edn! {:collection-id collection-id
                           :messages-staged (reduce + 0 (map :messages-staged results))
                           :complete? complete?
                           :errors (mapv #(select-keys % [:provider :error]) coverage-errors)
                           :providers (mapv (fn [{:keys [cursor-key cursor messages-staged advanced?]}]
                                              {:provider (first cursor-key)
                                               :complete? (:complete? cursor)
                                               :advanced? (boolean advanced?)
                                               :messages-staged messages-staged})
                                            results)}))))))))

(defn- opaque-cursor-id
  "Derive an opaque stable identifier from a provider and mailbox cursor key."
  [cursor-key]
  (sha256-hex (pr-str cursor-key)))

(defn- backfill-status!
  "Print backfill progress with opaque cursor IDs and no provider identities."
  [options]
  (store/with-state-lock!
    (:backfill-file options)
    (fn []
      (let [cursor-state (store/read-state! (:backfill-file options))]
        (print-edn!
         {:version 1
          :cursors (into {}
                         (map (fn [[cursor-key cursor]]
                                [(opaque-cursor-id cursor-key)
                                 (select-keys cursor [:phase :complete? :processed-count
                                                      :last-sent-at :updated-at
                                                      :incremental-last-sent-at :incremental-updated-at])]))
                         (:cursors cursor-state))})))))

(defn- scan-mail!
  "Scan only a fresh generation and persist consumption before cleanup."
  [options locales]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (let [previous-state (store/read-state! (:state-file options))
            coverage (:coverage previous-state)
            collection-id (:collection-id coverage)
            directory (when collection-id (collection-directory options collection-id))
            messages (if directory (store/read-messages! directory) [])
            cursor-state (when (:backfill-file options)
                           (cursor-state! (:backfill-file options) (store/read-edn! (:providers options))))
            persistent? (persistent-backfill-collection? cursor-state
                                                         (store/read-edn! (:providers options))
                                                         collection-id)
            fresh? (and collection-id (false? (:consumed? coverage)))
            effective-state (if fresh?
                              previous-state
                              (assoc previous-state :coverage
                                     (assoc coverage :complete? false :consumed? true
                                            :errors [{:provider :collection
                                                      :error "No fresh collection"}])))
            candidates (if fresh?
                         (follow-up/candidates locales messages (current-instant! options)
                                               (select-keys options [:unanswered-after-days]))
                         [])
            state (report/record-follow-ups effective-state candidates (current-instant! options))
            consumed-state (if persistent? state (assoc-in state [:coverage :consumed?] true))]
        (validate-providers! (store/read-edn! (:providers options)) (:providers options))
        (let [current-fingerprint (provider-fingerprint (store/read-edn! (:providers options)))
              coverage-fingerprint (:provider-fingerprint coverage)]
          (when (and (:backfill-file options) coverage-fingerprint
                     (not= current-fingerprint coverage-fingerprint))
            (throw (ex-info "Provider configuration changed; fetch a new collection before scan"
                            {:collection-id collection-id}))))
        (when (and (:backfill-file options)
                   (let [descriptors (:providers (store/read-edn! (:providers options)))]
                     (and (seq descriptors)
                          (every? #(= :command (:type %)) descriptors)))
                   (not (backfill-complete? cursor-state
                                            (store/read-edn! (:providers options)))))
          (throw (ex-info "Backfill incomplete; resume all providers before scan"
                          {:collection-id collection-id})))
        (store/save-state! (:state-file options) consumed-state)
        (when-not persistent?
          (store/reclaim-collections! (:messages-dir options) collection-id
                                      (true? (get-in consumed-state [:coverage :consumed?]))))
        (print-edn! {:messages-read (count messages)
                     :candidates (count candidates)
                     :pending (count (:pending consumed-state))
                     :fresh-collection (boolean fresh?)})))))

(defn- pending!
  "Print the current follow-up report from durable state."
  [options]
  (print-edn! (report/public-report
               (:pending (store/read-state! (:state-file options))))))

(defn- deliver-report!
  "Print the pending report without acknowledging transport delivery."
  [options]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (let [pending (:pending (store/read-state! (:state-file options)))]
        (when (seq pending)
          (print-edn! (report/public-report pending)))))))

(defn- acknowledge-report!
  "Clear a report only after explicit transport acknowledgement."
  [options]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (let [state (store/read-state! (:state-file options))
            pending-report (get-in state [:pending :follow-up])]
        (when pending-report
          (store/save-state! (:state-file options)
                             (report/acknowledge-report state (:report-id options)
                                                        (current-instant! options))))
        (print-edn! {:acknowledged (boolean pending-report)})))))

(defn- stage-mail!
  "Normalize, append, and clean private MCP input under the state lock."
  [options]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (try
        (let [state (store/read-state! (:state-file options))
              coverage (:coverage state)
              provider-config (store/read-edn! (:providers options))
              provider-id (:provider-id options)
              provider (some #(when (= provider-id (:id %)) %) (:providers provider-config))]
          (when (or (not= (:collection-id options) (:collection-id coverage))
                    (:consumed? coverage))
            (throw (ex-info "Collection generation is stale or already consumed"
                            {:collection-id (:collection-id options)})))
          (when-not provider
            (throw (ex-info "Unknown MCP provider" {:provider-id provider-id})))
          (when-not (= :mcp (:type provider))
            (throw (ex-info "MCP staging requires :type :mcp" {:provider-id provider-id})))
          (let [messages (json/read-str (slurp (:messages-file options)) :key-fn keyword)]
            (when-not (and (vector? messages) (every? map? messages))
              (throw (ex-info "MCP staging requires a JSON array of message objects" {})))
            (let [directory (collection-directory options (:collection-id coverage))
                  normalized (mapv #(mail-content/normalize-message provider {} %
                                                                    (:own-addresses provider-config))
                                   messages)
                  existing-identities (set (map message-identity (store/read-messages! directory)))
                  new-messages (new-message-batch existing-identities normalized)]
              (store/append-messages! directory new-messages)
              (print-edn! {:messages-staged (count new-messages)
                           :collection-id (:collection-id coverage)}))))
        (finally
          (java.nio.file.Files/deleteIfExists
           (.toPath (java.io.File. (:messages-file options)))))))))

(defn- record-coverage!
  "Resolve current-generation MCP coverage with sanitized errors."
  [options]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (let [state (store/read-state! (:state-file options))
            coverage (:coverage state)
            provider-id (:provider-id options)
            pending-providers (:pending-providers coverage)]
        (when (or (not= (:collection-id options) (:collection-id coverage))
                  (:consumed? coverage))
          (throw (ex-info "Collection generation is stale or already consumed"
                          {:provider-id provider-id})))
        (when-not (some #{provider-id} pending-providers)
          (throw (ex-info "Provider is not pending coverage acknowledgement"
                          {:provider-id provider-id})))
        (let [remaining-pending (vec (remove #{provider-id} pending-providers))
              reported-errors (mapv (fn [provider-error]
                                      {:provider provider-id
                                       :error (mail-content/redact-private-text (:error provider-error))})
                                    (:errors options))
              errors (vec (concat (remove #(= provider-id (:provider %)) (:errors coverage))
                                  reported-errors))
              next-coverage {:complete? (and (empty? remaining-pending) (empty? errors))
                             :errors errors
                             :pending-providers remaining-pending
                             :provider-fingerprint (:provider-fingerprint coverage)
                             :collection-id (:collection-id coverage)
                             :consumed? false
                             :fetched-at (current-instant! options)}]
          (store/save-state! (:state-file options) (assoc state :coverage next-coverage))
          (print-edn! {:provider provider-id :complete? (:complete? next-coverage)
                       :errors (count errors)}))))))

(defn- schedules!
  "Print cron schedules from the schedule nested in config.edn."
  [settings]
  (print-edn! (schedule/cron-schedules (:schedule settings))))

(defn main!
  "Load config and locales, then execute one follow-up command."
  [{:keys [command] :as options}]
  (let [settings (config/load-config! (or (:config options) "config.edn"))
        locales (config/load-locales! settings)
        runtime (runtime-options settings options)]
    (case command
      :schedules (schedules! settings)
      :backfill (backfill-mail! runtime)
      :backfill-status (backfill-status! runtime)
      :stage (stage-mail! runtime)
      :fetch (if (and (:backfill-file runtime)
                      (let [descriptors (:providers (store/read-edn! (:providers runtime)))]
                        (and (seq descriptors)
                             (every? #(= :command (:type %)) descriptors)))
                      (not (backfill-complete? (cursor-state! (:backfill-file runtime)
                                                              (store/read-edn! (:providers runtime)))
                                               (store/read-edn! (:providers runtime)))))
               (backfill-mail! runtime)
               (fetch-mail! runtime))
      :record-coverage (record-coverage! runtime)
      :scan (scan-mail! runtime locales)
      :pending (pending! runtime)
      :deliver (deliver-report! runtime)
      :ack (acknowledge-report! runtime)
      (throw (ex-info "Unknown command. Use schedules, backfill, backfill-status, stage, fetch, record-coverage, scan, pending, deliver or ack."
                      {:command command})))))
