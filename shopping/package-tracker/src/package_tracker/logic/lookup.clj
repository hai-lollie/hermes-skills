(ns package-tracker.logic.lookup
  (:require [clojure.string :as str]
            [package-tracker.logic.order-page :as order-page]
            [package-tracker.logic.page :as page]
            [package-tracker.logic.tracking :as tracking]
            [tick.core :as t]))

(def ^:private failure-reasons
  #{:no-tracking-link :captcha :blocked :page-error :browser-unavailable :no-events})

(def ^:private text-limit 80)

(defn- present
  "A map without the keys that have no value."
  [fields]
  (into {} (remove (comp nil? val)) fields))

(defn- entry-ids
  "Every ID a shipment's lookups may be logged under, the current one last."
  [state shipment-id]
  (concat (sort (get-in state [:shipments shipment-id :shipment-aliases])) [shipment-id]))

(defn- logged
  "All that was logged about a shipment under any of its IDs, the current one first."
  [log state shipment-id]
  (apply merge (map log (entry-ids state shipment-id))))

(defn- still-expected?
  "Whether a shipment had news since a moment, or is due on its day or later."
  [{:keys [estimated-delivery] :as shipment} moment]
  (or (t/>= (tracking/sent-at-instant shipment) moment)
      (<= (compare (subs (str moment) 0 10) (str estimated-delivery)) 0)))

(defn- open?
  "Whether a shipment still needs a page check."
  [state {:keys [lookback-days no-mail-merchants]} now [shipment-id {:keys [shipment]}]]
  (or (contains? (:pending state) shipment-id)
      (and (not (tracking/finished-statuses (:status shipment)))
           (or (some? (order-page/listed-shop no-mail-merchants (:merchant shipment)))
               (still-expected? shipment (t/<< (t/instant now) (t/new-duration lookback-days :days)))))))

(defn open-shipments
  "Every shipment a sweep must check, with its saved page, note and source mail."
  [state log settings now]
  (->> (sort-by key (:shipments state))
       (filter (partial open? state settings now))
       (mapv (fn [[shipment-id {:keys [shipment]}]]
               (let [entry (logged log state shipment-id)]
                 (present (merge (select-keys shipment [:merchant :order-id :tracking-code :carrier :status
                                                        :estimated-delivery :source :mailbox])
                                 {:shipment-id shipment-id
                                  :tracking-url (get entry "tracking_url")
                                  :note (get entry "note")
                                  :waiting? (contains? (:pending state) shipment-id)})))))))

(defn- found-problems
  "Each unusable field of a lookup whose page showed the parcel."
  [{:keys [status eta product delivery-code]}]
  [(when-not (contains? tracking/status-labels status)
     [:status (str "must be one of " (str/join ", " (sort (keys tracking/status-labels))))])
   (when-not (or (nil? eta) (page/iso-date? eta))
     [:eta "must be a date such as 2027-01-31, or left out"])
   (when-not (or (nil? product) (page/short-text? product text-limit))
     [:product "must be a short name, or left out"])
   (when-not (or (nil? delivery-code) (page/delivery-code? delivery-code))
     [:delivery-code "must be the page's code as quoted text, 3 to 20 letters or digits, or left out"])])

(defn- failed-problems
  "Each unusable field of a lookup whose page showed nothing."
  [{:keys [reason status delivery-code]}]
  [(when-not (failure-reasons reason)
     [:reason (str "must be one of " (str/join ", " (sort failure-reasons)))])
   (when status
     [:status "belongs to a :found lookup only"])
   (when (some? delivery-code)
     [:delivery-code "belongs to a :found lookup only"])])

(defn- lookup-problems
  "Each unusable field of a lookup, with what it must be."
  [{:keys [result page carrier event-at] :as reading}]
  (concat (case result
            :found (found-problems reading)
            :failed (failed-problems reading)
            [[:result "must be :found or :failed"]])
          [(when-not (or (nil? page) (page/link? page #{"http" "https"}))
             [:page "must be a full web address, or left out"])
           (when-not (or (nil? carrier) (page/short-text? carrier text-limit))
             [:carrier "must be a short name, or left out"])
           (when-not (or (nil? event-at) (page/short-text? event-at text-limit))
             [:event-at "must be the date and time as the page shows them, or left out"])]))

(defn- checked-entry
  "A lookup entry brought up to date, keeping what was noted."
  [entry shipment {:keys [result status eta event-at reason page carrier]} now]
  (if (= :found result)
    (merge entry
           {"result" "found" "status" (name status) "eta" eta "event_at" event-at "reason" nil "checked_at" now}
           (present {"tracking_url" page "carrier" carrier "tracking_code" (:tracking-code shipment)}))
    (merge (present {"tracking_url" page})
           entry
           {"result" "failed" "reason" (str/replace (name reason) "-" " ") "checked_at" now})))

(defn- reported-before?
  "Whether an earlier version already told the user exactly what a reminder says."
  [{:strs [reported]} {:keys [fingerprint]}]
  (and (= (some-> (:status fingerprint) name) (get reported "status"))
       (= (:estimated-delivery fingerprint) (get reported "eta"))))

(defn- with-page
  "The state and entry after a page was read, using an earlier version's mark only once."
  [state shipment-id entry reading now]
  (let [next-state (tracking/record-page state shipment-id reading now)
        reminder (tracking/reminder next-state shipment-id)
        settled? (get-in state [:shipments shipment-id :reported-mark-settled?])]
    (cond
      settled? {:state next-state :entry (dissoc entry "reported")}
      (nil? reminder) {:state next-state :entry entry}
      (reported-before? entry reminder) {:state (tracking/already-heard next-state shipment-id)
                                         :entry (dissoc entry "reported")}
      :else {:state next-state :entry (dissoc entry "reported")})))

(defn record
  "The state and log after one page check, refused unless every field is usable."
  [state log parcel-id {:keys [result] :as reading} now]
  (let [shipment-id (tracking/known-shipment-id state parcel-id)
        shipment (get-in state [:shipments shipment-id :shipment])
        entry (logged log state shipment-id)]
    (page/usable reading (lookup-problems reading))
    (let [checked (if (= :found result)
                    (with-page state shipment-id entry reading now)
                    {:state state :entry entry})]
      {:state (:state checked)
       :log (assoc (apply dissoc log (entry-ids state shipment-id))
                   shipment-id
                   (checked-entry (:entry checked) shipment reading now))})))

(defn- ahead?
  "Whether a date is after today in the user's timezone."
  [date timezone now]
  (t/> (t/date date) (t/date (t/in (t/instant now) timezone))))

(defn- message
  "What to send for a waiting reminder, dated only while its delivery is ahead."
  [{delivery-date :when :as reminder} timezone now]
  (cond-> (select-keys reminder [:what :news-id])
    (and delivery-date (ahead? delivery-date timezone now)) (assoc :when delivery-date)))

(defn answer
  "What one recorded page check leaves to send or do."
  [state parcel-id {:keys [result status]} {:keys [timezone]} now]
  (let [shipment-id (tracking/known-shipment-id state parcel-id)
        reminder (tracking/reminder state shipment-id)]
    (cond-> {:shipment-id shipment-id :result result}
      status (assoc :status status)
      reminder (merge (cond
                        (= :failed result) {:waiting? true}
                        (= :out-for-delivery status) {:next :alerts}
                        :else {:send (message reminder timezone now)})))))

(defn start-log
  "Log a newly added parcel's page, never rewriting an entry under any of its IDs."
  [log state shipment-id {:keys [page note]} now]
  (let [{:keys [status estimated-delivery]} (get-in state [:shipments shipment-id :shipment])]
    (if (some #(contains? log %) (entry-ids state shipment-id))
      log
      (assoc log shipment-id
             (merge {"result" "found" "status" (name status) "eta" estimated-delivery
                     "checked_at" now "tracking_url" page}
                    (present {"note" note}))))))

(defn forget
  "Drop a shipment's lookups under every ID it had."
  [log state parcel-id]
  (apply dissoc log (entry-ids state (tracking/known-shipment-id state parcel-id))))
