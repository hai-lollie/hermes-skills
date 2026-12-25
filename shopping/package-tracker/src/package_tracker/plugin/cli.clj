(ns package-tracker.plugin.cli
  (:require [package-tracker.logic.delivery-alert :as delivery-alert]
            [package-tracker.logic.delivery-schedule :as schedule]
            [package-tracker.logic.tracking :as tracking]
            [package-tracker.plugin.config :as config]
            [package-tracker.plugin.delivery :as delivery]
            [package-tracker.plugin.delivery-selection :as selection]
            [package-tracker.plugin.mail-reader :as mail-reader]
            [package-tracker.plugin.tracking-store :as store]
            [tick.core :as t]))

(defn- runtime-options
  "Merge explicit exec overrides into the loaded runtime configuration."
  [settings options]
  (merge (select-keys settings [:messages-dir :state-file :tempfile :mail])
         (select-keys options [:messages-dir :provider :staged-file :at :shipment-id :pulse-id :comes-at])))

(defn- current-instant!
  "Use the requested instant or read the current clock once."
  [options]
  (or (:at options) (str (t/instant))))

(defn- print-edn!
  "Print one machine-readable EDN value to standard output."
  [value]
  (println (pr-str value)))

(defn- fetch-mail!
  "Read mail through email-reader and write normalized runtime mail."
  [options]
  (let [fetched (mail-reader/fetch-mail! (:mail options) (select-keys options [:provider :staged-file]))]
    (store/write-messages! (:messages-dir options) (:messages fetched))
    (print-edn! {:messages-written (count (:messages fetched))
                 :errors (:errors fetched)
                 :coverage (:coverage fetched)
                 :awaiting-staging (:awaiting-staging fetched)})))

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

(defn- confirm-delivery!
  "Persist a user-confirmed delivery for one exact shipment ID."
  [options]
  (let [state (store/read-state! (:state-file options))
        next-state (tracking/confirm-delivery state (:shipment-id options)
                                              (current-instant! options))]
    (store/save-state! (:state-file options) (:tempfile options) next-state)
    (print-edn! {:confirmed (:shipment-id options)
                 :status (get-in next-state [:shipments (:shipment-id options) :shipment :status])
                 :pending (count (:pending next-state))})))

(defn- confirm-out-for-delivery!
  "Persist an out-for-delivery status read on a carrier page."
  [options]
  (let [now (current-instant! options)
        next-state (tracking/confirm-out-for-delivery (store/read-state! (:state-file options))
                                                      (:shipment-id options) now)]
    (store/save-state! (:state-file options) (:tempfile options) next-state)
    (print-edn! {:confirmed (:shipment-id options)
                 :alerts (count (tracking/out-for-delivery-alerts next-state now))})))

(defn- alerts!
  "Print unsent out-for-delivery alerts with the local time each should come."
  [options settings]
  (let [now (current-instant! options)
        alert-time (delivery-alert/alert-time (assoc (:alerts settings)
                                                     :timezone (get-in settings [:schedule :timezone]))
                                              now)]
    (print-edn! (mapv #(assoc % :when alert-time)
                      (tracking/out-for-delivery-alerts (store/read-state! (:state-file options)) now)))))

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
      :alerts (alerts! runtime settings)
      :confirm-delivery (confirm-delivery! runtime)
      :confirm-out-for-delivery (confirm-out-for-delivery! runtime)
      :ack (acknowledge-pulse! runtime)
      :deliver (deliver-reminders! runtime plugin)
      (throw (ex-info (str "Unknown command. Use schedules, fetch, scan, pending, alerts, confirm-delivery, "
                           "confirm-out-for-delivery, ack or deliver.")
                      {:command command})))))
