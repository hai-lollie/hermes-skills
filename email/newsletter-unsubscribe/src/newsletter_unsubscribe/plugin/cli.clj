(ns newsletter-unsubscribe.plugin.cli
  (:require [newsletter-unsubscribe.logic.newsletter :as newsletter]
            [newsletter-unsubscribe.logic.report :as report]
            [newsletter-unsubscribe.logic.schedule :as schedule]
            [newsletter-unsubscribe.plugin.campaign-store :as store]
            [newsletter-unsubscribe.plugin.config :as config]
            [newsletter-unsubscribe.plugin.mail-reader :as mail-reader]
            [tick.core :as t]))

(defn- runtime-options
  "Merge explicit exec overrides into the loaded runtime configuration."
  [settings options]
  (merge (select-keys settings [:messages-dir :state-file :lookback-days :frequency-window-days
                                :minimum-messages-per-window :excluded-senders :onboarding-window-days :mail])
         (select-keys options [:messages-dir :provider :staged-file :at :campaign-id :report-id :action
                               :verification-method])))

(defn- current-instant!
  "Use the requested instant or read the current clock once."
  [options]
  (or (:at options) (str (t/instant))))

(defn- print-edn!
  "Print one machine-readable EDN value to standard output."
  [value]
  (println (pr-str value)))

(defn- read-nothing?
  "Whether a fetch failed before it read any mail."
  [{:keys [messages errors]}]
  (and (empty? messages) (boolean (seq errors))))

(defn- fetch-mail!
  "Write fetched mail for the next scan; staged mail is added, a failed fetch adds none."
  [options]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (let [fetched (mail-reader/fetch-mail! (:lookback-days options) (:mail options)
                                             (select-keys options [:provider :staged-file]))
            write-messages! (if (:staged-file options) store/append-messages! store/write-messages!)]
        (when-not (read-nothing? fetched)
          (write-messages! (:messages-dir options) (:messages fetched)))
        (print-edn! {:messages-written (count (:messages fetched))
                     :errors (:errors fetched)
                     :coverage (:coverage fetched)
                     :awaiting-staging (:awaiting-staging fetched)})))))

(defn- scan-mail!
  "Scan runtime mail and atomically save campaign and outbox state."
  [options locales]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (let [scanned-at (current-instant! options)
            messages (store/read-messages! (:messages-dir options))
            previous-state (store/read-state! (:state-file options))
            campaigns (newsletter/campaigns
                       locales messages scanned-at
                       (select-keys options [:lookback-days :frequency-window-days
                                             :minimum-messages-per-window :excluded-senders
                                             :onboarding-window-days]))
            state (report/record-campaigns previous-state campaigns scanned-at)]
        (store/save-state! (:state-file options) state)
        (store/delete-messages! (:messages-dir options))
        (print-edn! {:messages-read (count messages)
                     :campaigns (count campaigns)
                     :pending (count (:pending state))
                     :waiting (count (:waiting state))})))))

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
            report-text (report/delivery-text state)]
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
