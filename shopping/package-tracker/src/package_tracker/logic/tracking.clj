(ns package-tracker.logic.tracking
  (:require [clojure.string :as str]
            [package-tracker.logic.held-code :as held-code]
            [package-tracker.logic.page :as page]
            [package-tracker.logic.shipment :as shipment]
            [tick.core :as t])
  (:import [java.nio.charset StandardCharsets]
           [java.security MessageDigest]
           [java.util HexFormat]))

(def ^:private shipment-fields
  [:merchant :product-name :order-id :carrier :tracking-code :status :estimated-delivery])

(def status-labels
  {:delivered "Delivered"
   :delivery-attempt "Delivery attempted"
   :recipient-unavailable "Delivery attempted, recipient unavailable"
   :out-for-delivery "Out for delivery"
   :damaged-return "Damaged, returning to sender"
   :return-to-sender "Returning to sender"
   :delayed "Delivery delayed"
   :exception "Delivery exception"
   :in-transit "In transit"
   :label-created "Shipping label created"
   :shipped "Shipped"
   :order-confirmed "Order confirmed"})

(def ^:private epoch
  (t/instant "1970-01-01T00:00:00Z"))

(defn shipment-identity
  "Identify a parcel by tracking code, then order, then source message."
  [parcel]
  (cond
    (:tracking-code parcel) (str "tracking:" (:tracking-code parcel))
    (:order-id parcel) (str "order:" (str/lower-case (or (:merchant parcel) "unknown"))
                            ":" (:order-id parcel))
    :else (str "message:" (get-in parcel [:source :provider])
               ":" (get-in parcel [:source :message-id]))))

(defn- identity-hash
  "Hash one normalized parcel identity for stable comparisons."
  [identity]
  (->> (.getBytes identity StandardCharsets/UTF_8)
       (.digest (MessageDigest/getInstance "SHA-256"))
       (.formatHex (HexFormat/of))))

(defn- tracking-identity
  "Hash a normalized tracking code when present."
  [parcel]
  (when-let [tracking-code (:tracking-code parcel)]
    (identity-hash (str "tracking:" (str/upper-case (str/trim tracking-code))))))

(defn- order-identity
  "Hash a normalized merchant-and-order identity when present."
  [parcel]
  (let [{:keys [merchant order-id]} parcel]
    (when (and merchant order-id)
      (identity-hash (str "order:" (str/lower-case (str/trim merchant))
                          ":" (str/upper-case (str/trim order-id)))))))

(defn- message-identity
  "Hash the exact provider and source message when present."
  [parcel]
  (let [{:keys [provider message-id]} (:source parcel)]
    (when (and provider message-id)
      (identity-hash (str "message:" provider ":" message-id)))))

(defn- consumed-message?
  "Recognize the current or any previously consolidated source message."
  [entry parcel]
  (let [incoming-message (message-identity parcel)]
    (and incoming-message
         (or (= incoming-message (message-identity (:shipment entry)))
             (contains? (:message-identities entry) incoming-message)))))

(defn- shared-parcel-identity?
  "Match strong identities without merging different tracking-coded parcels."
  [incoming stored]
  (let [incoming-tracking (tracking-identity incoming)
        stored-tracking (tracking-identity stored)
        incoming-message (message-identity incoming)
        incoming-order (order-identity incoming)]
    (or (and incoming-message (= incoming-message (message-identity stored)))
        (and incoming-tracking (= incoming-tracking stored-tracking))
        (and incoming-order
             (= incoming-order (order-identity stored))
             (or (nil? incoming-tracking) (nil? stored-tracking))))))

(defn matching-shipment-ids
  "Find unambiguous stored parcels sharing a normalized identity."
  [state parcel]
  (let [matches (->> (:shipments state)
                     (sort-by first)
                     (filter (fn [[_ entry]]
                               (or (consumed-message? entry parcel)
                                   (shared-parcel-identity? parcel (:shipment entry)))))
                     vec)
        incoming-tracking (tracking-identity parcel)
        stored-trackings (into #{} (keep #(tracking-identity (:shipment (second %)))) matches)
        ambiguous-order-update (and (nil? incoming-tracking) (> (count stored-trackings) 1))
        selected (if ambiguous-order-update
                   (remove (fn [[_ entry]]
                             (let [stored (:shipment entry)]
                               (and (tracking-identity stored)
                                    (not (consumed-message? entry parcel)))))
                           matches)
                   matches)]
    (mapv first selected)))

(defn sent-at-instant
  "Convert a parcel's sent-at value to an instant or the epoch."
  [parcel]
  (if-let [sent-at (:sent-at parcel)]
    (try
      (t/instant sent-at)
      (catch Exception _
        epoch))
    epoch))

(def finished-statuses
  #{:delivered :damaged-return :return-to-sender})

(defn- finished-behind-page?
  "Whether mail unseen when a carrier page was read already shows the parcel finished."
  [parcel page]
  (boolean (and (:mail-known-until page)
                (nil? (:status-source parcel))
                (finished-statuses (:status parcel))
                (t/> (sent-at-instant parcel) (t/instant (:mail-known-until page))))))

(def ^:private status-provenance
  [:status-source :status-confirmed-at :mail-known-until])

(def ^:private status-evidence
  (into [:status :status-sent-at] status-provenance))

(defn- settles?
  "Whether a parcel's delivery holds against another record of it."
  [parcel other]
  (and (= :delivered (:status parcel))
       (or (= :user-confirmed (:status-source parcel))
           (and (= :official-page (:status-source parcel))
                (nil? (:status-source other))))))

(defn- evidence-instant
  "When a parcel's record last held: when it was sent, or a later confirmation."
  [parcel]
  (t/max (sent-at-instant parcel)
         (sent-at-instant {:sent-at (:status-confirmed-at parcel)})))

(defn- latest-parcel
  "Merge parcel evidence without letting mail reopen a confirmed delivery."
  [existing incoming]
  (let [[earlier later] (sort-by evidence-instant [existing incoming])
        last-sent (:sent-at (last (sort-by sent-at-instant [existing incoming])))
        outdated (concat (when (and (:status later) (not (:status-source later))) status-provenance)
                         (when (:estimated-delivery later) [:date-withdrawn?]))
        by-recency (cond-> (merge-with (fn [earlier-value later-value] (or later-value earlier-value))
                                       (apply dissoc earlier outdated)
                                       later)
                     last-sent (assoc :sent-at last-sent)
                     (:date-withdrawn? later) (assoc :estimated-delivery nil))
        merged (if (finished-behind-page? earlier later)
                 (merge (apply dissoc by-recency status-evidence)
                        (select-keys earlier status-evidence))
                 by-recency)
        confirmed (cond
                    (settles? existing incoming) existing
                    (settles? incoming existing) incoming)]
    (if confirmed
      (assoc merged :status :delivered :estimated-delivery nil
             :status-source (:status-source confirmed)
             :status-confirmed-at (:status-confirmed-at confirmed))
      merged)))

(def ^:private pulse-product-name-limit 80)

(defn- pulse-product-name
  "Keep a product name recognizable without crowding out tracking details."
  [product-name]
  (when product-name
    (if (> (count product-name) pulse-product-name-limit)
      (str (subs product-name 0 (dec pulse-product-name-limit)) "…")
      product-name)))

(defn pending-delivery-date
  "Return an estimate only while the current parcel can still arrive."
  [{:keys [estimated-delivery status]}]
  (when (and estimated-delivery (not (finished-statuses status)))
    estimated-delivery))

(defn pulse-text
  "Shape one shipment into a Pulse reminder of at most 300 characters."
  [{:keys [merchant product-name order-id carrier tracking-code status] :as parcel}]
  (let [parcel-owner (str (or merchant "Package") (when order-id (str " order " order-id)))
        details [(pulse-product-name product-name)
                 (get status-labels status "Tracking update")
                 (when carrier (str "Carrier: " carrier))
                 (when tracking-code (str "Tracking: " tracking-code))
                 (when-let [delivery-date (pending-delivery-date parcel)]
                   (str "Estimated delivery: " delivery-date))]
        message (str parcel-owner ": " (str/join ". " (remove nil? details)) ".")]
    (if (> (count message) 300)
      (str (subs message 0 299) "…")
      message)))

(defn- pulse-reminder
  "Build a pending Pulse reminder and its shipment fingerprint."
  [parcel-id parcel fingerprint scanned-at]
  (let [reminder {:shipment-id parcel-id
                  :fingerprint fingerprint
                  :what (pulse-text parcel)
                  :created-at scanned-at}]
    (if-let [delivery-date (pending-delivery-date parcel)]
      (assoc reminder :when delivery-date)
      reminder)))

(defn- historical-update?
  "Return true for old delivered or order-confirmation mail."
  [parcel scanned-at]
  (let [cutoff (t/<< (t/instant scanned-at) (t/new-duration 2 :days))]
    (and (#{:delivered :order-confirmed} (:status parcel))
         (neg? (compare (sent-at-instant parcel) cutoff)))))

(defn- with-alert-marker
  "Mark an entry whose out-for-delivery notice predates the once-only marker."
  [entry]
  (if (and (not (:out-for-delivery-alerted-at entry))
           (= :out-for-delivery (get-in entry [:last-notified-fingerprint :status])))
    (assoc entry :out-for-delivery-alerted-at (or (get-in entry [:last-pulse :acknowledged-at])
                                                  :before-alerts))
    entry))

(defn- out-for-delivery?
  "Whether a pending reminder announces a parcel out for delivery."
  [reminder]
  (= :out-for-delivery (get-in reminder [:fingerprint :status])))

(defn- told
  "What a fingerprint tells the user: its fields with a value, and no date once finished."
  [{:keys [status] :as fingerprint}]
  (into {}
        (remove (fn [[field value]]
                  (or (nil? value)
                      (and (= :estimated-delivery field) (finished-statuses status)))))
        fingerprint))

(defn- same-news?
  "Whether two fingerprints tell the user the same."
  [fingerprint other]
  (= (told fingerprint) (told other)))

(defn- alerted-day
  "The day the last alert was about: the one it named, else the day it was sent."
  [{:keys [out-for-delivery-alerted-at out-for-delivery-alerted-for last-notified-fingerprint]}]
  (or out-for-delivery-alerted-for
      (:estimated-delivery last-notified-fingerprint)
      (when (page/iso-instant? out-for-delivery-alerted-at)
        (str (t/date (t/in (t/instant out-for-delivery-alerted-at) "UTC"))))))

(defn- moved-day?
  "Whether a delivery date differs from the one the last alert was about."
  [entry delivery-date]
  (let [alerted-for (alerted-day entry)]
    (boolean (and (:out-for-delivery-alerted-at entry) alerted-for delivery-date (not= delivery-date alerted-for)))))

(defn- already-alerted?
  "Whether this parcel's day out for delivery was already announced."
  [entry {:keys [status status-source estimated-delivery]}]
  (boolean (and (= :out-for-delivery status)
                (:out-for-delivery-alerted-at entry)
                (not (and (= :official-page status-source)
                          (moved-day? entry estimated-delivery))))))

(defn- unsent-day?
  "Whether a waiting alert is about another day than the last one sent."
  [entry reminder]
  (and (out-for-delivery? reminder)
       (moved-day? entry (get-in reminder [:fingerprint :estimated-delivery]))))

(defn- latest-acknowledgement
  "Choose the most recently acknowledged shipment entry."
  [entries]
  (->> entries
       (filter :last-pulse)
       (sort-by #(or (get-in % [:last-pulse :acknowledged-at]) ""))
       last))

(defn- merge-shipment-entries
  "Consolidate parcel evidence while retaining its acknowledgement history."
  [entries latest fingerprint]
  (let [acknowledged (latest-acknowledgement entries)
        last-notified (if (some #(same-news? fingerprint (:last-notified-fingerprint %)) entries)
                        fingerprint
                        (:last-notified-fingerprint acknowledged))
        consumed-messages (into #{} (remove nil?)
                                (concat (mapcat :message-identities entries)
                                        (keep #(message-identity (:shipment %)) entries)
                                        [(message-identity latest)]))
        merged (apply merge-with (fn [earlier-value later-value] (or later-value earlier-value)) entries)]
    (cond-> (assoc (merge merged (held-code/merged entries))
                   :shipment latest :fingerprint fingerprint :message-identities consumed-messages)
      acknowledged (assoc :last-pulse (:last-pulse acknowledged))
      last-notified (assoc :last-notified-fingerprint last-notified))))

(defn- retain-pending-reminder
  "Keep unchanged outbox work under the consolidated shipment ID."
  [state parcel-id pending]
  (if pending
    (assoc-in state [:pending parcel-id] (assoc pending :shipment-id parcel-id))
    (update state :pending dissoc parcel-id)))

(defn- keep-alert-silent
  "Record a repeated day out; only a page takes back an unsent alert for another day."
  [state parcel-id fingerprint reminders {:keys [status-source]}]
  (let [entry (get-in state [:shipments parcel-id])
        unsent (when-not (= :official-page status-source)
                 (first (filter #(unsent-day? entry %) reminders)))]
    (if unsent
      (retain-pending-reminder state parcel-id unsent)
      (assoc-in state [:shipments parcel-id :last-notified-fingerprint]
                (assoc fingerprint :estimated-delivery (alerted-day entry))))))

(defn- record-parcel
  "Merge one parcel and enqueue only meaningful notification changes."
  [state parcel scanned-at]
  (let [incoming-id (shipment-identity parcel)
        matches (matching-shipment-ids state parcel)
        matching-ids (if (seq matches) matches [incoming-id])
        entries (->> matching-ids
                     (keep #(get-in state [:shipments %]))
                     (map with-alert-marker))
        latest (reduce latest-parcel nil (conj (mapv :shipment entries) parcel))
        parcel-id (shipment-identity latest)
        fingerprint (select-keys latest shipment-fields)
        merged-entry (let [merged (merge-shipment-entries entries latest fingerprint)]
                       (assoc merged :shipment-aliases
                              (into #{} (concat (mapcat :shipment-aliases entries)
                                                (remove #{parcel-id} matching-ids)))))
        last-notified (:last-notified-fingerprint merged-entry)
        pending-candidates (->> matching-ids
                                (keep #(get-in state [:pending %]))
                                (sort-by #(or (:created-at %) "")))
        pending (first pending-candidates)
        current-pending (->> pending-candidates
                             (filter #(same-news? fingerprint (:fingerprint %)))
                             first)
        next-state (as-> state tracking-state
                     (update tracking-state :shipments #(apply dissoc % matching-ids))
                     (update tracking-state :pending #(apply dissoc % matching-ids))
                     (assoc-in tracking-state [:shipments parcel-id] merged-entry))]
    (cond
      (already-alerted? merged-entry latest)
      (keep-alert-silent next-state parcel-id fingerprint pending-candidates parcel)

      (same-news? fingerprint last-notified)
      (retain-pending-reminder next-state parcel-id current-pending)

      (and (= :delivered (:status latest))
           (= :user-confirmed (:status-source latest)))
      (retain-pending-reminder
       (assoc-in next-state [:shipments parcel-id :last-notified-fingerprint] fingerprint)
       parcel-id current-pending)

      (historical-update? latest scanned-at)
      (retain-pending-reminder
       (assoc-in next-state [:shipments parcel-id :last-notified-fingerprint] fingerprint)
       parcel-id current-pending)

      :else
      (assoc-in next-state [:pending parcel-id]
                (merge (pulse-reminder parcel-id latest fingerprint scanned-at)
                       (select-keys pending [:created-at]))))))

(defn record-messages
  "Fold normalized mail into durable shipment and outbox state."
  [locales state messages scanned-at]
  (reduce (fn [tracking-state message]
            (if-let [parcel (shipment/shipment-from-message locales message)]
              (record-parcel tracking-state parcel scanned-at)
              tracking-state))
          (assoc (or state {}) :version 1)
          messages))

(defn- stored-shipment-id
  "Resolve a consolidated alias to its current durable shipment ID."
  [state parcel-id]
  (or (when (contains? (:shipments state) parcel-id) parcel-id)
      (some (fn [[shipment-id entry]]
              (when (contains? (:shipment-aliases entry) parcel-id)
                shipment-id))
            (sort-by first (:shipments state)))))

(defn known-shipment-id
  "The current ID behind a shipment ID or one of its former IDs, refused when unknown."
  [state parcel-id]
  (or (stored-shipment-id state parcel-id)
      (throw (ex-info "No shipment matches the supplied ID"
                      {:reason :unknown-shipment :problems [[:shipment-id "matches no tracked shipment"]]}))))

(defn add-parcel
  "Track a parcel the user already knows about, leaving one already tracked untouched."
  [state parcel]
  (let [parcel-id (shipment-identity parcel)
        fingerprint (select-keys parcel shipment-fields)]
    (if (stored-shipment-id state parcel-id)
      state
      (-> (assoc state :version 1)
          (assoc-in [:shipments parcel-id] {:shipment parcel
                                            :fingerprint fingerprint
                                            :last-notified-fingerprint fingerprint})))))

(defn remove-parcel
  "Stop tracking one parcel and drop its reminder."
  [state parcel-id]
  (let [shipment-id (known-shipment-id state parcel-id)]
    (-> state
        (update :shipments dissoc shipment-id)
        (update :pending dissoc shipment-id))))

(def ^:private date-withdrawing-statuses
  #{:delayed :exception :delivery-attempt :recipient-unavailable})

(defn- confirmed-on-page
  "A stored parcel whose status its official page confirmed, with the mail known by then."
  [parcel source read-at]
  (assoc parcel
         :status-source source
         :status-confirmed-at read-at
         :mail-known-until (or (:mail-known-until parcel) (str (sent-at-instant parcel)))))

(defn- withdraws-date?
  "Whether a newly read status ends the date the user knows."
  [parcel {:keys [status eta]}]
  (or (finished-statuses status)
      (and (nil? eta)
           (date-withdrawing-statuses status)
           (not= status (:status parcel)))))

(defn- without-date
  "A parcel whose known delivery date no longer holds."
  [parcel]
  (assoc parcel :estimated-delivery nil :date-withdrawn? true))

(defn- read-on-page
  "A stored parcel with what its official page showed at one moment."
  [parcel {:keys [status source eta product] :as page} read-at]
  (cond-> (assoc (confirmed-on-page parcel source read-at)
                 :status status
                 :status-sent-at read-at
                 :sent-at read-at)
    product (assoc :product-name product)
    eta (-> (assoc :estimated-delivery eta) (dissoc :date-withdrawn?))
    (withdraws-date? parcel page) without-date))

(defn- unchanged-on-page?
  "Whether a page shows the stored status and no other date or product name."
  [parcel {:keys [status eta product]}]
  (and (= status (:status parcel))
       (or (nil? eta) (= eta (:estimated-delivery parcel)))
       (or (nil? product) (= product (:product-name parcel)))))

(defn- page-source
  "The source a reading counts as: after an alert, only a page naming its day is news."
  [entry {:keys [status eta]}]
  (if (and (= :out-for-delivery status)
           (nil? eta)
           (:out-for-delivery-alerted-at entry))
    :official-carrier
    :official-page))

(defn record-page
  "Store what an official page shows, queued only when it is news to the user."
  [state parcel-id {:keys [status eta] :as page} read-at]
  (let [shipment-id (known-shipment-id state parcel-id)
        {:keys [shipment] :as entry} (with-alert-marker (get-in state [:shipments shipment-id]))
        source (page-source entry page)
        alert-due? (and (= :out-for-delivery status)
                        (or (contains? (:pending state) shipment-id)
                            (moved-day? entry eta)))]
    (cond
      (= :user-confirmed (:status-source shipment))
      (throw (page/refusal :user-confirmed [[:shipment-id "names a parcel the user already confirmed"]]))

      (or alert-due? (not (unchanged-on-page? shipment page)))
      (record-parcel state (read-on-page shipment (assoc page :source source) read-at) read-at)

      :else
      (assoc-in state [:shipments shipment-id :shipment]
                (cond-> (confirmed-on-page shipment source read-at)
                  (finished-statuses status) without-date)))))

(defn already-heard
  "Drop a shipment's reminder because an earlier version told the user the same."
  [state shipment-id]
  (if-let [reminder (get-in state [:pending shipment-id])]
    (-> state
        (update-in [:shipments shipment-id] assoc
                   :last-notified-fingerprint (:fingerprint reminder)
                   :reported-mark-settled? true)
        (update :pending dissoc shipment-id))
    state))

(defn- news-id
  "A short code for one waiting reminder: what it tells and since when it waits."
  [{:keys [fingerprint created-at]}]
  (subs (identity-hash (pr-str [created-at (into (sorted-map) (told fingerprint))])) 0 8))

(defn reminder
  "A shipment's waiting reminder with the code of its news, or nil."
  [state shipment-id]
  (when-let [waiting (get-in state [:pending shipment-id])]
    (assoc waiting :news-id (news-id waiting))))

(defn holding-news
  "Return the state while a reminder still holds the news that was sent, else refuse."
  [state parcel-id sent-news-id]
  (let [waiting (reminder state (known-shipment-id state parcel-id))]
    (cond
      (nil? waiting)
      (throw (page/refusal :nothing-pending [[:shipment-id "has no waiting reminder"]]))

      (not= sent-news-id (:news-id waiting))
      (throw (page/refusal :news-changed [[:news-id (str "must be the code printed with the text that was sent; "
                                                         "the reminder may hold newer news")]]))

      :else
      state)))

(defn confirm-delivery
  "Record a user-confirmed delivery and suppress its obsolete reminder."
  [state parcel-id confirmed-at]
  (let [shipment-id (known-shipment-id state parcel-id)
        confirmed (assoc (get-in state [:shipments shipment-id :shipment])
                         :status :delivered
                         :estimated-delivery nil
                         :status-source :user-confirmed
                         :status-confirmed-at confirmed-at)
        fingerprint (select-keys confirmed shipment-fields)]
    (-> state
        (assoc-in [:shipments shipment-id :shipment] confirmed)
        (assoc-in [:shipments shipment-id :fingerprint] fingerprint)
        (assoc-in [:shipments shipment-id :last-notified-fingerprint] fingerprint)
        (update :pending dissoc shipment-id))))

(defn confirm-out-for-delivery
  "Record a carrier page showing the parcel out for delivery, alerting only once."
  [state parcel-id confirmed-at]
  (let [parcel (get-in state [:shipments (known-shipment-id state parcel-id) :shipment])]
    (if (finished-statuses (:status parcel))
      state
      (record-parcel state
                     (read-on-page parcel {:status :out-for-delivery :source :official-carrier} confirmed-at)
                     confirmed-at))))

(defn- fresh-evidence?
  "Whether the parcel's current status was mailed or confirmed within the last day."
  [parcel now]
  (t/>= (sent-at-instant {:sent-at (:status-sent-at parcel)})
        (t/<< (t/instant now) (t/new-duration 1 :days))))

(defn out-for-delivery-alerts
  "Unsent reminders for parcels out for delivery now, ready without validation."
  [state now]
  (->> (sort-by first (:pending state))
       (map second)
       (filter out-for-delivery?)
       (filter #(fresh-evidence? (get-in state [:shipments (:shipment-id %) :shipment]) now))
       (mapv #(select-keys % [:shipment-id :what]))))

(defn acknowledge-pulse
  "Mark a reminder as told; an undated alert counts for the user's own day."
  [state parcel-id pulse-response acknowledged-at timezone]
  (let [shipment-id (stored-shipment-id state parcel-id)]
    (if-let [pending (get-in state [:pending shipment-id])]
      (cond-> (-> state
                  (update-in [:shipments shipment-id] with-alert-marker)
                  (update-in [:shipments shipment-id] assoc
                             :last-notified-fingerprint (:fingerprint pending)
                             :reported-mark-settled? true)
                  (assoc-in [:shipments shipment-id :last-pulse]
                            (assoc pulse-response :acknowledged-at acknowledged-at))
                  (update :pending dissoc shipment-id))
        (out-for-delivery? pending)
        (update-in [:shipments shipment-id] assoc
                   :out-for-delivery-alerted-at acknowledged-at
                   :out-for-delivery-alerted-for (or (get-in pending [:fingerprint :estimated-delivery])
                                                     (str (t/date (t/in (t/instant acknowledged-at) timezone))))))
      (throw (ex-info "No pending Pulse reminder for shipment"
                      {:reason :nothing-pending :problems [[:shipment-id "has no waiting reminder"]]})))))
