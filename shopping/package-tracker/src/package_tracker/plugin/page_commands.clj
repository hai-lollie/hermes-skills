(ns package-tracker.plugin.page-commands
  (:require [package-tracker.logic.lookup :as lookup]
            [package-tracker.logic.order-page :as order-page]
            [package-tracker.logic.tracking :as tracking]
            [package-tracker.plugin.tracking-store :as store]))

(defn- save!
  "Write the lookup log, then the state, each only when it changed."
  [{:keys [state-file tempfile lookup-log]} {:keys [state log]} {next-state :state next-log :log}]
  (when (not= log next-log)
    (store/save-lookups! lookup-log next-log))
  (when (not= state next-state)
    (store/save-state! state-file tempfile next-state)))

(defn- saved!
  "The tracked shipments and their lookup log as they are on disk."
  [{:keys [state-file lookup-log]}]
  {:state (store/read-state! state-file) :log (store/read-lookups! lookup-log)})

(defn add-order!
  "Track one parcel read on a signed-in order page of a shop that sends no mail."
  [{:keys [no-mail-merchants] :as settings} order now]
  (let [parcel (order-page/order-parcel no-mail-merchants order now)
        parcel-id (tracking/shipment-identity parcel)
        {:keys [state log] :as before} (saved! settings)
        next-state (tracking/add-parcel state parcel)
        added? (not= state next-state)]
    (when added?
      (save! settings before {:state next-state :log (lookup/start-log log parcel-id parcel order now)}))
    {:shipment-id parcel-id :added? added?}))

(defn open-shipments!
  "The shops to read by hand and every shipment whose page needs a check."
  [{:keys [mail no-mail-merchants] :as settings} now]
  (let [{:keys [state log]} (saved! settings)]
    {:no-mail-merchants (vec no-mail-merchants)
     :shipments (lookup/open-shipments state log {:lookback-days (:lookback-days mail)
                                                  :no-mail-merchants no-mail-merchants}
                                       now)}))

(defn record-lookup!
  "Log one page check and answer whether it is news and what to do next."
  [settings {:keys [shipment-id] :as reading} now]
  (let [{:keys [state log] :as before} (saved! settings)
        next-log (lookup/log-lookup log state shipment-id reading now)]
    (save! settings before {:state state :log next-log})
    (lookup/outcome state next-log shipment-id now)))

(defn acknowledge-lookup!
  "Mark a page result as told to the user."
  [settings {:keys [shipment-id pulse-id]}]
  (let [{:keys [state log] :as before} (saved! settings)]
    (save! settings before {:state state :log (lookup/acknowledge log state shipment-id pulse-id)})
    {:acknowledged shipment-id}))

(defn settle-lookup!
  "Mark a page result as told when the reminder just sent said the same."
  [settings shipment-id]
  (let [{:keys [state log] :as before} (saved! settings)]
    (save! settings before {:state state :log (lookup/settle log state shipment-id)})))

(defn correct-status!
  "Replace a mailed status with the one an official page shows."
  [{:keys [state-file tempfile]} {:keys [shipment-id] :as page} now]
  (let [state (store/read-state! state-file)
        next-state (tracking/correct-status state shipment-id page now)
        current-id (tracking/known-shipment-id next-state shipment-id)]
    (store/save-state! state-file tempfile next-state)
    {:corrected current-id
     :status (get-in next-state [:shipments current-id :shipment :status])
     :pending (count (:pending next-state))}))

(defn remove-shipment!
  "Stop tracking one shipment and forget its reminder and lookups."
  [settings {:keys [shipment-id]}]
  (let [{:keys [state log] :as before} (saved! settings)
        next-state (tracking/remove-parcel state shipment-id)]
    (save! settings before {:state next-state :log (lookup/forget log state shipment-id)})
    {:removed shipment-id
     :shipments (count (:shipments next-state))
     :pending (count (:pending next-state))}))
