(ns package-tracker.plugin.cli
  (:require [package-tracker.logic.delivery-schedule :as schedule]
            [package-tracker.logic.tracking :as tracking]
            [package-tracker.plugin.config :as config]
            [package-tracker.plugin.delivery :as delivery]
            [package-tracker.plugin.delivery-selection :as selection]
            [package-tracker.plugin.mail-provider :as mail]
            [package-tracker.plugin.tracking-store :as store]
            [tick.core :as t]))

(defn- runtime-options
  "Merge explicit exec overrides into the loaded runtime configuration."
  [settings options]
  (merge (select-keys settings [:messages-dir :state-file :tempfile])
         (select-keys options [:messages-dir :providers :at :shipment-id :pulse-id :comes-at])))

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
  (let [provider-config (store/read-edn! (:providers options))
        search-query (select-keys provider-config [:lookback-days :query-terms])
        providers (mail/command-providers! (:providers provider-config))
        collected (mail/collect-mail! providers search-query)]
    (store/write-messages! (:messages-dir options) (:messages collected))
    (print-edn! {:messages-written (count (:messages collected))
                 :errors (:errors collected)
                 :mcp-providers (mapv :id (filter #(= :mcp (:type %))
                                                  (:providers provider-config)))})))

(defn- scan-mail!
  "Scan runtime mail and save state through the configured tempfile."
  [options locales]
  (let [messages (store/read-messages! (:messages-dir options))
        previous-state (store/read-state! (:state-file options))
        state (tracking/record-messages locales previous-state messages (current-instant! options))]
    (store/save-state! (:state-file options) (:tempfile options) state)
    (store/delete-messages! (:messages-dir options))
    (print-edn! {:messages-read (count messages)
                 :pending (vec (vals (:pending state)))})))

(defn- acknowledge-pulse!
  "Persist a successful Pulse acknowledgement for one shipment."
  [options]
  (let [state (store/read-state! (:state-file options))
        pulse-response (cond-> {:id (:pulse-id options)}
                         (:comes-at options) (assoc :comes-at (:comes-at options)))
        next-state (tracking/acknowledge-pulse state (:shipment-id options)
                                               pulse-response (current-instant! options))]
    (store/save-state! (:state-file options) (:tempfile options) next-state)
    (print-edn! {:acknowledged (:shipment-id options) :pending (count (:pending next-state))})))

(defn- deliver-reminders!
  "Deliver and durably acknowledge each pending reminder in order."
  [options plugin]
  (let [pending (vec (vals (:pending (store/read-state! (:state-file options)))))
        delivered-at (current-instant! options)
        next-state (reduce (fn [state reminder]
                             (let [response (delivery/deliver-reminder! plugin reminder)
                                   next-state (tracking/acknowledge-pulse
                                               state (:shipment-id reminder) response delivered-at)]
                               (store/save-state! (:state-file options) (:tempfile options) next-state)
                               next-state))
                           (store/read-state! (:state-file options))
                           pending)]
    (print-edn! {:delivered (count pending) :pending (count (:pending next-state))})))

(defn- pending!
  "Print all unacknowledged Pulse reminders from durable state."
  [options]
  (print-edn! (vec (vals (:pending (store/read-state! (:state-file options)))))))

(defn- schedules!
  "Print cron schedules from the schedule nested in config.edn."
  [settings]
  (print-edn! (schedule/cron-schedules (:schedule settings))))

(defn main!
  "Load config, locales and delivery plugin, then execute a command."
  [{:keys [command] :as options}]
  (let [settings (config/load-config! (or (:config options) "config.edn"))
        locales (config/load-locales! settings)
        runtime (runtime-options settings options)
        dependencies (merge {:scheduler-publish! println}
                            (select-keys options [:pulse-add! :scheduler-publish!]))
        plugin (or (:delivery-plugin options) (selection/delivery-plugin dependencies))]
    (case command
      :schedules (schedules! settings)
      :fetch (fetch-mail! runtime)
      :scan (scan-mail! runtime locales)
      :pending (pending! runtime)
      :ack (acknowledge-pulse! runtime)
      :deliver (deliver-reminders! runtime plugin)
      (throw (ex-info "Unknown command. Use schedules, fetch, scan, pending, ack or deliver."
                      {:command command})))))
