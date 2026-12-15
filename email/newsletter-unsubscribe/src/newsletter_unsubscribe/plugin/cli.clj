(ns newsletter-unsubscribe.plugin.cli
  (:require [newsletter-unsubscribe.logic.newsletter :as newsletter]
            [newsletter-unsubscribe.logic.report :as report]
            [newsletter-unsubscribe.logic.schedule :as schedule]
            [newsletter-unsubscribe.plugin.campaign-store :as store]
            [newsletter-unsubscribe.plugin.config :as config]
            [newsletter-unsubscribe.plugin.mail-provider :as mail]
            [tick.core :as t]))

(defn- runtime-options
  "Merge explicit exec overrides into the loaded runtime configuration."
  [settings options]
  (merge {:providers "providers.edn"}
         (select-keys settings [:messages-dir :state-file :lookback-days :frequency-window-days
                                :minimum-messages-per-window :excluded-senders :onboarding-window-days])
         (select-keys options [:messages-dir :providers :at :campaign-id :report-id :action :verification-method])))

(defn- current-instant!
  "Use the requested instant or read the current clock once."
  [options]
  (or (:at options) (str (t/instant))))

(defn- print-edn!
  "Print one machine-readable EDN value to standard output."
  [value]
  (println (pr-str value)))

(defn- fetch-mail!
  "Fetch command-backed providers and write normalized runtime mail."
  [options]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (let [provider-config (store/read-edn! (:providers options))
            search-query (merge (select-keys provider-config [:query-terms])
                                (select-keys options [:lookback-days]))
            providers (mail/command-providers! (:providers provider-config))
            collected (mail/collect-mail! providers search-query)]
        (store/write-messages! (:messages-dir options) (:messages collected))
        (print-edn! {:messages-written (count (:messages collected))
                     :errors (:errors collected)
                     :mcp-providers (mapv :id (filter #(= :mcp (:type %))
                                                      (:providers provider-config)))})))))

(defn- scan-mail!
  "Scan runtime mail and atomically save campaign and outbox state."
  [options locales]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (let [messages (store/read-messages! (:messages-dir options))
            previous-state (store/read-state! (:state-file options))
            campaigns (newsletter/campaigns
                       locales messages (current-instant! options)
                       (select-keys options [:lookback-days :frequency-window-days
                                             :minimum-messages-per-window :excluded-senders
                                             :onboarding-window-days]))
            state (report/record-campaigns previous-state campaigns (current-instant! options))]
        (store/save-state! (:state-file options) state)
        (store/delete-messages! (:messages-dir options))
        (print-edn! {:messages-read (count messages)
                     :campaigns (count campaigns)
                     :pending (count (:pending state))})))))

(defn- pending!
  "Print the unacknowledged weekly report from durable state."
  [options]
  (print-edn! (:pending (store/read-state! (:state-file options)))))

(defn- deliver-report!
  "Print the pending report without acknowledging transport delivery."
  [options]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (let [state (store/read-state! (:state-file options))
            report-text (get-in state [:pending :weekly :text])]
        (when report-text
          (println report-text))))))

(defn- acknowledge-report!
  "Clear a report only after explicit transport acknowledgement."
  [options]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (let [state (store/read-state! (:state-file options))
            pending-report (get-in state [:pending :weekly])]
        (when pending-report
          (store/save-state! (:state-file options)
                             (report/acknowledge-report state (:report-id options)
                                                        (current-instant! options))))
        (print-edn! {:acknowledged (boolean pending-report)})))))

(defn- resolve-campaign!
  "Record an externally verified unsubscribe or Trash action."
  [options]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (let [state (store/read-state! (:state-file options))
            next-state (report/resolve-campaign state (:campaign-id options) (:action options)
                                                (current-instant! options)
                                                (select-keys options [:verification-method]))]
        (store/save-state! (:state-file options) next-state)
        (print-edn! {:resolved true})))))

(defn- schedules!
  "Print cron schedules from the schedule nested in config.edn."
  [settings]
  (print-edn! (schedule/cron-schedules (:schedule settings))))

(defn main!
  "Load config and locales, then execute one newsletter command."
  [{:keys [command] :as options}]
  (let [settings (config/load-config! (or (:config options) "config.edn"))
        locales (config/load-locales! settings)
        runtime (runtime-options settings options)]
    (case command
      :schedules (schedules! settings)
      :fetch (fetch-mail! runtime)
      :scan (scan-mail! runtime locales)
      :pending (pending! runtime)
      :deliver (deliver-report! runtime)
      :ack (acknowledge-report! runtime)
      :resolve (resolve-campaign! runtime)
      (throw (ex-info "Unknown command. Use schedules, fetch, scan, pending, deliver, ack or resolve."
                      {:command command})))))
