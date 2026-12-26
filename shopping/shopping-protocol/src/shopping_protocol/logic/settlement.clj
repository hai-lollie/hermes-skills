(ns shopping-protocol.logic.settlement
  (:import [java.time Duration OffsetDateTime]
           [java.time.format DateTimeParseException]))

(def ^:private live-statuses #{"settled" "unsettled" "pending" "authorized"})

(def ^:private failed-statuses #{"denied" "canceled" "cancelled" "reversed"})

(def ^:private window-before (Duration/ofHours 1))

(def ^:private window-after (Duration/ofDays 7))

(defn- refuse
  "Throw for a charge field that cannot be read."
  [field value]
  (throw (ex-info (str "Unreadable charge field: " (name field)) {:reason :invalid-charge :field field :value value})))

(defn- moment
  "Read an ISO time with offset, refusing anything else."
  [field text]
  (try (.toInstant (OffsetDateTime/parse (str text)))
       (catch DateTimeParseException _ (refuse field text))))

(defn- amount
  "A signed charge amount given as a number or a decimal string; negative is a credit."
  [value]
  (try (bigdec value)
       (catch Exception _ (refuse :amount value))))

(defn- same-currency?
  "True unless both the order and the charge name a currency and the two differ."
  [order charge]
  (or (nil? (:currency order)) (nil? (:currency charge)) (= (:currency order) (:currency charge))))

(defn- near-order?
  "True when a charge falls from an hour before the order to the window after it."
  [{:keys [placed-at]} charge]
  (let [placed (moment :placed-at placed-at)
        at (moment :at (:at charge))]
    (not (or (.isBefore at (.minus placed window-before)) (.isAfter at (.plus placed window-after))))))

(defn- order-charge?
  "True when a charge has the order's total and currency and falls near the order time."
  [order charge]
  (and (== (amount (:total order)) (amount (:amount charge))) (same-currency? order charge) (near-order? order charge)))

(defn- order-refund?
  "True when a live credit gives back the order's total near the order time."
  [order charge]
  (and (live-statuses (:status charge)) (== (- (amount (:total order))) (amount (:amount charge)))
       (same-currency? order charge) (near-order? order charge)))

(defn settlement-verdict
  "What the bank's charges say about an order: paid, pending, refunded, denied or doubled."
  [order charges]
  (let [matching (filterv #(order-charge? order %) charges)
        credits (filterv #(order-refund? order %) charges)
        unknown (remove (into live-statuses failed-statuses) (map :status matching))
        live (filterv #(live-statuses (:status %)) matching)
        ids (fn [charges] (mapv :id charges))]
    (cond-> (cond
              (seq unknown) {:verdict :unknown-status :statuses (vec (distinct unknown)) :charge-ids (ids matching)}
              (< 1 (count live)) {:verdict :possible-double-charge :charge-ids (ids live)}
              (seq credits) {:verdict :refunded :charge-ids (ids live)}
              (= "settled" (:status (first live))) {:verdict :settled :charge-ids (ids live)}
              (seq live) {:verdict :authorized-not-posted :charge-ids (ids live)}
              (seq matching) {:verdict :denied :charge-ids (ids matching)}
              :else {:verdict :not-found-yet})
      (seq credits) (assoc :credit-ids (ids credits)))))
