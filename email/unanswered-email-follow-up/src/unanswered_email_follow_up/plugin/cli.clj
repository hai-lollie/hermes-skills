(ns unanswered-email-follow-up.plugin.cli
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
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
         (select-keys settings [:messages-dir :state-file :unanswered-after-days])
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

(defn- fetch-mail!
  "Stage a fresh collection with durable coverage and generation identity."
  [options]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (let [provider-config (store/read-edn! (:providers options))]
        (when (not-any? #(and (string? %) (not (str/blank? %)))
                        (:own-addresses provider-config))
          (throw (ex-info "Configure own-addresses before fetching follow-up mail"
                          {:providers-file (:providers options)})))
        (let [search-query (select-keys provider-config [:lookback-days :query-terms :own-addresses])
              providers (mail/command-providers! (:providers provider-config))
              collected (mail/collect-mail! providers search-query)
              mcp-providers (mapv :id (filter #(= :mcp (:type %)) (:providers provider-config)))
              coverage-errors (vec (concat (:errors collected)
                                           (map (fn [provider-id]
                                                  {:provider provider-id
                                                   :error "MCP coverage acknowledgement required"})
                                                mcp-providers)))
              collection-id (str (UUID/randomUUID))
              fetched-at (current-instant! options)
              staging-errors (if (seq coverage-errors)
                               coverage-errors
                               [{:provider :collection :error "Collection staging in progress"}])]
          (store/save-state! (:state-file options)
                             (assoc (store/read-state! (:state-file options))
                                    :coverage {:complete? false :errors staging-errors
                                               :pending-providers mcp-providers
                                               :collection-id collection-id :consumed? false
                                               :fetched-at fetched-at}))
          (store/write-messages! (collection-directory options collection-id) (:messages collected))
          (store/reclaim-collections! (:messages-dir options) collection-id false)
          (store/save-state! (:state-file options)
                             (assoc (store/read-state! (:state-file options))
                                    :coverage {:complete? (empty? coverage-errors)
                                               :errors coverage-errors
                                               :pending-providers mcp-providers
                                               :collection-id collection-id :consumed? false
                                               :fetched-at fetched-at}))
          (print-edn! {:messages-written (count (:messages collected))
                       :errors (mapv #(select-keys % [:provider :error]) coverage-errors)
                       :mcp-providers mcp-providers
                       :collection-id collection-id}))))))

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
            consumed-state (assoc-in state [:coverage :consumed?] true)]
        (store/save-state! (:state-file options) consumed-state)
        (store/reclaim-collections! (:messages-dir options) collection-id
                                    (true? (get-in consumed-state [:coverage :consumed?])))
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
          (let [messages (json/read-str (slurp (:messages-file options)) :key-fn keyword)]
            (when-not (and (vector? messages) (every? map? messages))
              (throw (ex-info "MCP staging requires a JSON array of message objects" {})))
            (let [directory (collection-directory options (:collection-id coverage))
                  normalized (mapv #(mail-content/normalize-message provider {} %
                                                                    (:own-addresses provider-config))
                                   messages)
                  identity-of (fn [message]
                                [(name (:provider message)) (:mailbox message)
                                 (:envelope-id message) (:message-id message)
                                 (:thread-id message) (:sent-at message) (:subject message)])
                  existing-identities (set (map identity-of (store/read-messages! directory)))
                  new-messages (vec (remove #(contains? existing-identities (identity-of %))
                                            normalized))]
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
      :stage (stage-mail! runtime)
      :fetch (fetch-mail! runtime)
      :record-coverage (record-coverage! runtime)
      :scan (scan-mail! runtime locales)
      :pending (pending! runtime)
      :deliver (deliver-report! runtime)
      :ack (acknowledge-report! runtime)
      (throw (ex-info "Unknown command. Use schedules, stage, fetch, record-coverage, scan, pending, deliver or ack."
                      {:command command})))))
