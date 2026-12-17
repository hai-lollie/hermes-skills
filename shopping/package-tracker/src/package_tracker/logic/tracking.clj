(ns package-tracker.logic.tracking
  (:require [clojure.string :as str]
            [package-tracker.logic.shipment :as shipment]
            [tick.core :as t]))

(def ^:private shipment-fields
  [:merchant :product-name :order-id :carrier :tracking-code :status :estimated-delivery])

(def ^:private status-labels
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

(defn- sent-at-instant
  "Convert a parcel's sent-at value to an instant or the epoch."
  [parcel]
  (if-let [sent-at (:sent-at parcel)]
    (try
      (t/instant sent-at)
      (catch Exception _
        epoch))
    epoch))

(defn- latest-parcel
  "Merge parcel evidence without overriding a user-confirmed delivery."
  [existing incoming]
  (let [[earlier later] (if (pos? (compare (sent-at-instant existing) (sent-at-instant incoming)))
                          [incoming existing]
                          [existing incoming])
        merged (merge-with (fn [earlier-value later-value] (or later-value earlier-value)) earlier later)]
    (if (and (= :delivered (:status existing))
             (= :user-confirmed (:status-source existing)))
      (assoc merged :status :delivered :estimated-delivery nil)
      merged)))

(def ^:private pulse-product-name-limit 80)

(def ^:private delivery-estimate-exclusions
  #{:delivered :damaged-return :return-to-sender})

(defn- pulse-product-name
  "Keep a product name recognizable without crowding out tracking details."
  [product-name]
  (when product-name
    (if (> (count product-name) pulse-product-name-limit)
      (str (subs product-name 0 (dec pulse-product-name-limit)) "…")
      product-name)))

(defn- pending-delivery-date
  "Return an estimate only while the current parcel can still arrive."
  [{:keys [estimated-delivery status]}]
  (when (and estimated-delivery (not (delivery-estimate-exclusions status)))
    estimated-delivery))

(defn- pulse-text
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

(defn- record-parcel
  "Merge one parcel and enqueue only meaningful notification changes."
  [state parcel scanned-at]
  (let [parcel-id (shipment-identity parcel)
        existing (get-in state [:shipments parcel-id])
        latest (latest-parcel (:shipment existing) parcel)
        fingerprint (select-keys latest shipment-fields)
        last-notified (:last-notified-fingerprint existing)
        pending (get-in state [:pending parcel-id])
        next-state (assoc-in state [:shipments parcel-id]
                             (assoc existing :shipment latest :fingerprint fingerprint))]
    (cond
      (= fingerprint last-notified)
      (update next-state :pending dissoc parcel-id)

      (historical-update? latest scanned-at)
      (assoc-in next-state [:shipments parcel-id :last-notified-fingerprint] fingerprint)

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

(defn confirm-delivery
  "Record a user-confirmed delivery and suppress its obsolete reminder."
  [state parcel-id confirmed-at]
  (let [existing (get-in state [:shipments parcel-id])]
    (when-not existing
      (throw (ex-info "No shipment matches the supplied ID" {:shipment-id parcel-id})))
    (let [confirmed (assoc (:shipment existing)
                           :status :delivered
                           :estimated-delivery nil
                           :status-source :user-confirmed
                           :status-confirmed-at confirmed-at)
          fingerprint (select-keys confirmed shipment-fields)]
      (-> state
          (assoc-in [:shipments parcel-id :shipment] confirmed)
          (assoc-in [:shipments parcel-id :fingerprint] fingerprint)
          (assoc-in [:shipments parcel-id :last-notified-fingerprint] fingerprint)
          (update :pending dissoc parcel-id)))))

(defn acknowledge-pulse
  "Mark a pending shipment fingerprint as accepted by Pulse."
  [state parcel-id pulse-response acknowledged-at]
  (if-let [pending (get-in state [:pending parcel-id])]
    (-> state
        (assoc-in [:shipments parcel-id :last-notified-fingerprint] (:fingerprint pending))
        (assoc-in [:shipments parcel-id :last-pulse]
                  (assoc pulse-response :acknowledged-at acknowledged-at))
        (update :pending dissoc parcel-id))
    (throw (ex-info "No pending Pulse reminder for shipment" {:shipment-id parcel-id}))))
