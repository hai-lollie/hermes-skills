(ns unanswered-email-follow-up.plugin.cli
  (:require [clojure.string :as str]
            [unanswered-email-follow-up.logic.follow-up :as follow-up]
            [unanswered-email-follow-up.logic.mail :as mail-content]
            [unanswered-email-follow-up.logic.report :as report]
            [unanswered-email-follow-up.logic.schedule :as schedule]
            [unanswered-email-follow-up.plugin.config :as config]
            [unanswered-email-follow-up.plugin.follow-up-store :as store]
            [unanswered-email-follow-up.plugin.mail-provider :as mail]
            [tick.core :as t]))

(defn- runtime-options
  "Merge explicit exec overrides into the loaded runtime configuration."
  [settings options]
  (merge {:providers "providers.edn"}
         (select-keys settings [:messages-dir :state-file :unanswered-after-days])
         (select-keys options [:messages-dir :providers :at :report-id :provider-id :errors])))

(defn- current-instant!
  "Use the requested instant or read the current clock once."
  [options]
  (or (:at options) (str (t/instant))))

(defn- print-edn!
  "Print one machine-readable EDN value to standard output."
  [value]
  (println (pr-str value)))

(defn- fetch-mail!
  "Fetch commands and require explicit MCP coverage acknowledgement."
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
                                                mcp-providers)))]
          (store/write-messages! (:messages-dir options) (:messages collected))
          (store/save-state! (:state-file options)
                             (assoc (store/read-state! (:state-file options))
                                    :coverage {:complete? (empty? coverage-errors)
                                               :errors coverage-errors
                                               :pending-providers mcp-providers
                                               :fetched-at (current-instant! options)}))
          (print-edn! {:messages-written (count (:messages collected))
                       :errors (:errors collected)
                       :mcp-providers mcp-providers}))))))

(defn- scan-mail!
  "Scan runtime mail and atomically save follow-up report state."
  [options locales]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (let [messages (store/read-messages! (:messages-dir options))
            previous-state (store/read-state! (:state-file options))
            candidates (follow-up/candidates locales messages (current-instant! options)
                                             (select-keys options [:unanswered-after-days]))
            state (report/record-follow-ups previous-state candidates (current-instant! options))]
        (store/save-state! (:state-file options) state)
        (store/delete-messages! (:messages-dir options))
        (print-edn! {:messages-read (count messages)
                     :candidates (count candidates)
                     :pending (count (:pending state))})))))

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

(defn- record-coverage!
  "Resolve one pending MCP provider with sanitized coverage errors."
  [options]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (let [state (store/read-state! (:state-file options))
            coverage (:coverage state)
            provider-id (:provider-id options)
            pending-providers (:pending-providers coverage)]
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
      :fetch (fetch-mail! runtime)
      :record-coverage (record-coverage! runtime)
      :scan (scan-mail! runtime locales)
      :pending (pending! runtime)
      :deliver (deliver-report! runtime)
      :ack (acknowledge-report! runtime)
      (throw (ex-info "Unknown command. Use schedules, fetch, record-coverage, scan, pending, deliver or ack."
                      {:command command})))))
