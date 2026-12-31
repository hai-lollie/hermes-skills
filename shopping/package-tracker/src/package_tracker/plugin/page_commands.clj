(ns package-tracker.plugin.page-commands
  (:require [package-tracker.logic.delivery-code :as delivery-code]
            [package-tracker.logic.lookup :as lookup]
            [package-tracker.logic.order-page :as order-page]
            [package-tracker.logic.tracking :as tracking]
            [package-tracker.plugin.tracking-store :as store]))

(defn- saved!
  "The tracked shipments and their lookup log as they are on disk."
  [{:keys [state-file lookup-log]}]
  {:state (store/read-state! state-file) :log (store/read-lookups! lookup-log)})

(defn- save!
  "Write the state, then the lookup log, each only when it changed."
  [{:keys [state-file tempfile lookup-log]} before {:keys [state log]}]
  (when (not= state (:state before))
    (store/save-state! state-file tempfile state))
  (when (not= log (:log before))
    (store/save-lookups! lookup-log log)))

(defn- page-settings
  "The settings that decide which shipments are open and what day it is."
  [{:keys [mail no-mail-merchants timezone]}]
  {:lookback-days (:lookback-days mail) :no-mail-merchants no-mail-merchants :timezone timezone})

(defn add-order!
  "Track one parcel read on a signed-in order page of a shop that sends no mail."
  [{:keys [no-mail-merchants] :as settings} order now]
  (let [parcel (order-page/order-parcel no-mail-merchants order now)
        {:keys [state log] :as before} (saved! settings)
        next-state (tracking/add-parcel state parcel)
        shipment-id (tracking/known-shipment-id next-state (tracking/shipment-identity parcel))]
    (save! settings before {:state next-state :log (lookup/start-log log next-state shipment-id order now)})
    {:shipment-id shipment-id :added? (not= state next-state)}))

(defn open-shipments!
  "The shops to read by hand and every shipment whose page needs a check."
  [{:keys [no-mail-merchants] :as settings} now]
  (let [{:keys [state log]} (saved! settings)]
    {:no-mail-merchants (vec no-mail-merchants)
     :shipments (lookup/open-shipments state log (page-settings settings) now)}))

(defn record-lookup!
  "Record one page check and answer with exactly what is left to send or do."
  [{:keys [timezone] :as settings} {:keys [shipment-id] :as reading} now]
  (let [{:keys [state log] :as before} (saved! settings)
        after (update (lookup/record state log shipment-id reading now)
                      :state delivery-code/record-page-code shipment-id reading timezone now)
        answer (lookup/answer (:state after) shipment-id reading (page-settings settings) now)]
    (save! settings before after)
    (cond-> answer
      (delivery-code/code-due? (:state after) (:shipment-id answer) timezone now) (assoc :next :codes))))

(defn remove-shipment!
  "Forget one shipment's lookups, then stop tracking it and drop its reminder."
  [settings {:keys [shipment-id]}]
  (let [{:keys [state log] :as before} (saved! settings)
        next-state (tracking/remove-parcel state shipment-id)
        forgotten {:state state :log (lookup/forget log state shipment-id)}]
    (save! settings before forgotten)
    (save! settings forgotten (assoc forgotten :state next-state))
    {:removed (tracking/known-shipment-id state shipment-id)
     :shipments (count (:shipments next-state))
     :pending (count (:pending next-state))}))
