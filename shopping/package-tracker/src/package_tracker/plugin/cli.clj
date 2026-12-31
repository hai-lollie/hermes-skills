(ns package-tracker.plugin.cli
  (:require [package-tracker.logic.delivery-alert :as delivery-alert]
            [package-tracker.logic.delivery-code :as delivery-code]
            [package-tracker.logic.delivery-schedule :as schedule]
            [package-tracker.logic.page :as page]
            [package-tracker.logic.tracking :as tracking]
            [package-tracker.plugin.config :as config]
            [package-tracker.plugin.delivery :as delivery]
            [package-tracker.plugin.delivery-selection :as selection]
            [package-tracker.plugin.mail-reader :as mail-reader]
            [package-tracker.plugin.page-commands :as pages]
            [package-tracker.plugin.tracking-store :as store]
            [tick.core :as t]))

(def ^:private lock-wait-ms 60000)

(defn- runtime-options
  "Merge explicit exec overrides into the loaded runtime configuration."
  [settings options]
  (merge {:lock-wait-ms lock-wait-ms
          :timezone (get-in settings [:schedule :timezone])}
         (select-keys settings [:messages-dir :state-file :tempfile :lookup-log :no-mail-merchants :mail])
         (select-keys options [:messages-dir :provider :staged-file :at :shipment-id :pulse-id :comes-at :news-id
                               :code-id :lock-wait-ms])))

(defn- waiting-reminders
  "Every unsent reminder with the code that acknowledges it."
  [state]
  (mapv #(tracking/reminder state %) (keys (:pending state))))

(defn- current-instant!
  "Use the requested instant or read the current clock once."
  [options]
  (or (:at options) (str (t/instant))))

(defn- print-edn!
  "Print one machine-readable EDN value to standard output."
  [value]
  (println (pr-str value)))

(defn- with-lock!
  "Run work as the only tracker command that saves."
  [options work!]
  (store/with-lock! (:state-file options) (:lock-wait-ms options) work!))

(defn- fetch-mail!
  "Write fetched mail for the next scan; a staged file is only consumed under the lock."
  [{:keys [staged-file] :as options}]
  (let [read! #(mail-reader/fetch-mail! (:mail options) (select-keys options [:provider :staged-file]))
        searched (when-not staged-file (read!))
        fetched (with-lock! options #(let [fetched (or searched (read!))]
                                       (store/write-messages! (:messages-dir options) (:messages fetched))
                                       fetched))]
    (print-edn! {:messages-written (count (:messages fetched))
                 :errors (:errors fetched)
                 :coverage (:coverage fetched)
                 :awaiting-staging (:awaiting-staging fetched)})))

(defn- scan-mail!
  "Scan runtime mail and save state through the configured tempfile."
  [{:keys [timezone] :as options} locales]
  (let [now (current-instant! options)
        messages (store/read-messages! (:messages-dir options))
        shipping-news (mapv #(delivery-code/without-codes locales %) messages)
        state (-> (store/read-state! (:state-file options))
                  (as-> previous-state (tracking/record-messages locales previous-state shipping-news now))
                  (delivery-code/record-mailed-codes locales messages timezone now))]
    (store/save-state! (:state-file options) (:tempfile options) state)
    (store/delete-messages! (:messages-dir options))
    (print-edn! {:messages-read (count messages)
                 :codes (count (delivery-code/due-codes state timezone now))
                 :pending (waiting-reminders state)})))

(defn- confirm-delivery!
  "Persist a user-confirmed delivery for one exact shipment ID."
  [options]
  (let [next-state (tracking/confirm-delivery (store/read-state! (:state-file options)) (:shipment-id options)
                                              (current-instant! options))
        shipment-id (tracking/known-shipment-id next-state (:shipment-id options))]
    (store/save-state! (:state-file options) (:tempfile options) next-state)
    (print-edn! {:confirmed shipment-id
                 :status (get-in next-state [:shipments shipment-id :shipment :status])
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
  "Print unsent out-for-delivery alerts, without those a waiting delivery code will tell."
  [{:keys [timezone] :as options} settings]
  (let [now (current-instant! options)
        state (store/read-state! (:state-file options))
        told-by-code (delivery-code/told-by-code state timezone now)
        alert-time (delivery-alert/alert-time (assoc (:alerts settings) :timezone timezone) now)]
    (print-edn! (into []
                      (comp (remove (comp told-by-code :shipment-id))
                            (map #(assoc %
                                         :when alert-time
                                         :news-id (:news-id (tracking/reminder state (:shipment-id %))))))
                      (tracking/out-for-delivery-alerts state now)))))

(defn- codes!
  "Print the delivery codes the user has to hear now, and whether that must be silent."
  [{:keys [timezone] :as options} settings]
  (let [now (current-instant! options)
        quiet? (delivery-alert/quiet-now? (assoc (:alerts settings) :timezone timezone) now)]
    (print-edn! (mapv #(assoc % :quiet? quiet?)
                      (delivery-code/due-codes (store/read-state! (:state-file options)) timezone now)))))

(defn- acknowledge-code!
  "Persist that one delivery code reached the user, only while it is still the one due."
  [{:keys [shipment-id code-id timezone] :as options}]
  (let [now (current-instant! options)
        next-state (delivery-code/acknowledge-code (store/read-state! (:state-file options)) shipment-id code-id
                                                   timezone now)]
    (store/save-state! (:state-file options) (:tempfile options) next-state)
    (print-edn! {:acknowledged shipment-id :codes (count (delivery-code/due-codes next-state timezone now))})))

(defn- acknowledge-pulse!
  "Persist that one reminder reached the user, only while it still holds that news."
  [options]
  (let [state (tracking/holding-news (store/read-state! (:state-file options)) (:shipment-id options)
                                     (:news-id options))
        pulse-response (cond-> {:id (:pulse-id options)}
                         (:comes-at options) (assoc :comes-at (:comes-at options)))
        next-state (tracking/acknowledge-pulse state (:shipment-id options) pulse-response
                                               (current-instant! options) (:timezone options))]
    (store/save-state! (:state-file options) (:tempfile options) next-state)
    (print-edn! {:acknowledged (:shipment-id options) :pending (count (:pending next-state))})))

(defn- deliver-reminders!
  "Deliver and durably acknowledge each pending reminder in order."
  [options plugin]
  (let [pending (vec (vals (:pending (store/read-state! (:state-file options)))))
        delivered-at (current-instant! options)
        next-state (reduce (fn [state reminder]
                             (let [response (delivery/deliver-reminder! plugin reminder)
                                   next-state (tracking/acknowledge-pulse state (:shipment-id reminder) response
                                                                          delivered-at (:timezone options))]
                               (store/save-state! (:state-file options) (:tempfile options) next-state)
                               next-state))
                           (store/read-state! (:state-file options))
                           pending)]
    (print-edn! {:delivered (count pending) :pending (count (:pending next-state))})))

(defn- pending!
  "Print all unacknowledged Pulse reminders from durable state."
  [options]
  (print-edn! (waiting-reminders (store/read-state! (:state-file options)))))

(defn- schedules!
  "Print cron schedules from the schedule nested in config.edn."
  [settings]
  (print-edn! (schedule/cron-schedules (:schedule settings))))

(def ^:private saving-commands
  #{:scan :confirm-delivery :confirm-out-for-delivery :ack :ack-code :deliver :add-order :record-lookup
    :remove-shipment})

(def ^:private local-day-commands
  "Commands whose answer depends on the user's local time."
  #{:scan :alerts :codes :ack-code :record-lookup :ack :deliver})

(defn- run-command!
  "Execute one command with its loaded settings and delivery plugin."
  [{:keys [command] :as options} settings runtime plugin]
  (case command
    :schedules (schedules! settings)
    :fetch (fetch-mail! runtime)
    :scan (scan-mail! runtime (config/load-locales! settings))
    :pending (pending! runtime)
    :alerts (alerts! runtime settings)
    :codes (codes! runtime settings)
    :confirm-delivery (confirm-delivery! runtime)
    :confirm-out-for-delivery (confirm-out-for-delivery! runtime)
    :ack (acknowledge-pulse! runtime)
    :ack-code (acknowledge-code! runtime)
    :deliver (deliver-reminders! runtime plugin)
    :add-order (print-edn! (pages/add-order! runtime options (current-instant! runtime)))
    :open-shipments (print-edn! (pages/open-shipments! runtime (current-instant! runtime)))
    :record-lookup (print-edn! (pages/record-lookup! runtime options (current-instant! runtime)))
    :remove-shipment (print-edn! (pages/remove-shipment! runtime options))
    (throw (ex-info (str "Unknown command. Use schedules, fetch, scan, pending, alerts, codes, confirm-delivery, "
                         "confirm-out-for-delivery, ack, ack-code, deliver, add-order, open-shipments, "
                         "record-lookup or remove-shipment.")
                    {:command command}))))

(defn main!
  "Load config and delivery plugin, then execute a command, alone when it saves."
  [{:keys [command at] :as options}]
  (page/usable options [(when-not (or (nil? at) (page/iso-instant? at))
                          [:at "must be a moment in UTC such as 2027-01-31T12:00:00Z, or left out"])])
  (let [settings (config/load-config! (or (:config options) "config.edn"))
        runtime (runtime-options settings options)
        dependencies (merge {:scheduler-publish! println}
                            (select-keys options [:pulse-add! :scheduler-publish!]))
        plugin (or (:delivery-plugin options) (selection/delivery-plugin dependencies))
        work! #(run-command! options settings runtime plugin)]
    (when (local-day-commands command)
      (schedule/usable-timezone (:timezone runtime)))
    (if (saving-commands command)
      (with-lock! runtime work!)
      (work!))))
