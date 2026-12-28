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
  "Every ID a shipment's lookups may be logged under, the current one first."
  [state shipment-id]
  (cons shipment-id (sort (get-in state [:shipments shipment-id :shipment-aliases]))))

(defn- logged
  "The lookup entry of a shipment, under its current or a former ID."
  [log state shipment-id]
  (some log (entry-ids state shipment-id)))

(defn- open?
  "Whether a shipment still needs a page check."
  [state {:keys [lookback-days no-mail-merchants]} now [shipment-id {:keys [shipment]}]]
  (or (contains? (:pending state) shipment-id)
      (and (not (tracking/finished-statuses (:status shipment)))
           (or (some? (order-page/listed-shop no-mail-merchants (:merchant shipment)))
               (t/>= (tracking/sent-at-instant shipment)
                     (t/<< (t/instant now) (t/new-duration lookback-days :days)))))))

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
  [{:keys [status eta]}]
  [(when-not (contains? tracking/status-labels status)
     [:status (str "must be one of " (str/join ", " (sort (keys tracking/status-labels))))])
   (when-not (or (nil? eta) (page/iso-date? eta))
     [:eta "must be a date such as 2027-01-31, or left out"])])

(defn- failed-problems
  "Each unusable field of a lookup whose page showed nothing."
  [{:keys [reason status]}]
  [(when-not (failure-reasons reason)
     [:reason (str "must be one of " (str/join ", " (sort failure-reasons)))])
   (when status
     [:status "belongs to a :found lookup only"])])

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
  "A lookup entry brought up to date, keeping what was reported and noted."
  [entry shipment {:keys [result status eta event-at reason page carrier]} now]
  (if (= :found result)
    (merge entry
           {"result" "found" "status" (name status) "eta" eta "event_at" event-at "reason" nil "checked_at" now}
           (present {"tracking_url" page "carrier" carrier "tracking_code" (:tracking-code shipment)}))
    (merge (present {"tracking_url" page})
           entry
           {"result" "failed" "reason" (str/replace (name reason) "-" " ") "checked_at" now})))

(defn log-lookup
  "Log what one page check showed, refused unless every field is usable."
  [log state parcel-id reading now]
  (let [shipment-id (tracking/known-shipment-id state parcel-id)]
    (page/usable reading (lookup-problems reading))
    (assoc (apply dissoc log (entry-ids state shipment-id))
           shipment-id
           (checked-entry (logged log state shipment-id) (get-in state [:shipments shipment-id :shipment])
                          reading now))))

(defn- shown
  "The status and date a logged page showed."
  [entry]
  {:status (keyword (get entry "status")) :estimated-delivery (get entry "eta")})

(defn- known
  "The status and date the user last heard, from a page or else from mail."
  [tracked entry]
  (if-let [reported (get entry "reported")]
    (shown reported)
    (merge {:estimated-delivery nil}
           (select-keys (:last-notified-fingerprint tracked) [:status :estimated-delivery]))))

(defn- ahead?
  "Whether a date is after today."
  [date now]
  (t/> (t/date date) (t/date (t/in (t/instant now) "UTC"))))

(defn- news
  "The text to send about a page result, dated when its delivery is still ahead."
  [shipment now]
  (let [delivery-date (tracking/pending-delivery-date shipment)]
    (cond-> {:notify? true :what (tracking/pulse-text shipment)}
      (and delivery-date (ahead? delivery-date now)) (assoc :when delivery-date))))

(defn- pending-step
  "What to do with a waiting reminder once its page was read."
  [{waiting-status :status waiting-date :estimated-delivery} {:keys [status estimated-delivery]}]
  (let [finished? (tracking/finished-statuses status)]
    (cond
      (and (= waiting-status status) (or finished? (= waiting-date estimated-delivery))) :deliver-pending
      (and waiting-date (nil? estimated-delivery) (not finished?)) :leave-pending
      :else :correct-status)))

(defn- moved-date?
  "Whether a parcel already alerted as out for delivery shows another date."
  [{:keys [out-for-delivery-alerted-at shipment]} entry {:keys [estimated-delivery]}]
  (boolean (and out-for-delivery-alerted-at
                estimated-delivery
                (not= estimated-delivery (if-let [reported (get entry "reported")]
                                           (get reported "eta")
                                           (:estimated-delivery shipment))))))

(defn- found-outcome
  "What to tell the user and do next after a page showed the parcel."
  [state shipment-id entry now]
  (let [tracked (get-in state [:shipments shipment-id])
        page (shown entry)
        status (:status page)
        pending (get-in state [:pending shipment-id])
        told-now (news (merge (:shipment tracked) page) now)
        silent {:notify? false}]
    (cond
      (= :out-for-delivery status)
      (assoc (if (moved-date? tracked entry page) told-now silent) :next :confirm-out-for-delivery)

      (= :delivered status)
      (assoc (if (= status (:status (known tracked entry))) silent told-now) :next :confirm-delivery)

      pending
      (assoc silent :next (pending-step (:fingerprint pending) page))

      (tracking/finished-statuses status)
      (assoc silent :next :correct-status)

      (= page (known tracked entry))
      silent

      :else
      told-now)))

(defn outcome
  "Whether a logged lookup is news for the user, its text and the next command."
  [state log parcel-id now]
  (let [shipment-id (tracking/known-shipment-id state parcel-id)
        entry (logged log state shipment-id)]
    (if (= "found" (get entry "result"))
      (merge {:shipment-id shipment-id :result :found :status (:status (shown entry))}
             (found-outcome state shipment-id entry now))
      (cond-> {:shipment-id shipment-id :result :failed :notify? false}
        (contains? (:pending state) shipment-id) (assoc :next :leave-pending)))))

(defn- reported-now
  "An entry marked as told to the user exactly as its page showed it."
  [entry]
  (assoc entry "reported" (select-keys entry ["result" "status" "eta"])))

(defn acknowledge
  "Mark a found lookup as told to the user, refused when there is none."
  [log state parcel-id pulse-id]
  (let [shipment-id (tracking/known-shipment-id state parcel-id)
        entry (logged log state shipment-id)]
    (when-not (= "found" (get entry "result"))
      (throw (ex-info "No found lookup to acknowledge for this shipment"
                      {:reason :no-found-lookup :shipment-id parcel-id})))
    (assoc (apply dissoc log (entry-ids state shipment-id))
           shipment-id
           (cond-> (reported-now entry)
             pulse-id (assoc "pulse_id" pulse-id)))))

(defn settle
  "Mark a found lookup as told when a reminder just told the user the same."
  [log state parcel-id]
  (let [shipment-id (tracking/known-shipment-id state parcel-id)
        entry (logged log state shipment-id)
        page (shown entry)
        told (get-in state [:shipments shipment-id :last-notified-fingerprint])]
    (if (and (= "found" (get entry "result"))
             (= (:status told) (:status page))
             (or (nil? (:estimated-delivery page))
                 (= (:estimated-delivery told) (:estimated-delivery page))))
      (acknowledge log state shipment-id nil)
      log)))

(defn start-log
  "Log a newly added parcel's page as already told, never rewriting an entry."
  [log shipment-id {:keys [status estimated-delivery]} {:keys [page note]} now]
  (if (contains? log shipment-id)
    log
    (assoc log shipment-id
           (reported-now (merge {"result" "found" "status" (name status) "eta" estimated-delivery
                                 "checked_at" now "tracking_url" page}
                                (present {"note" note}))))))

(defn forget
  "Drop a shipment's lookups under every ID it had."
  [log state parcel-id]
  (apply dissoc log (entry-ids state (tracking/known-shipment-id state parcel-id))))
