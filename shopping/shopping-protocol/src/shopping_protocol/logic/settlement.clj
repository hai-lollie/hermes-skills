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
  "The size of a charge amount given as a number or a decimal string."
  [value]
  (try (abs (bigdec value))
       (catch Exception _ (refuse :amount value))))

(defn- order-charge?
  "True when a charge has the order's total and falls near the time the order was placed."
  [{:keys [total placed-at]} charge]
  (let [placed (moment :placed-at placed-at)
        at (moment :at (:at charge))]
    (and (== (amount total) (amount (:amount charge)))
         (not (.isBefore at (.minus placed window-before)))
         (not (.isAfter at (.plus placed window-after))))))

(defn settlement-verdict
  "Read the bank's charges for an order: settled, authorized, denied, missing or doubled."
  [order charges]
  (let [matching (filterv #(order-charge? order %) charges)
        unknown (remove (into live-statuses failed-statuses) (map :status matching))
        live (filterv #(live-statuses (:status %)) matching)
        ids (fn [charges] (mapv :id charges))]
    (cond
      (seq unknown) {:verdict :unknown-status :statuses (vec (distinct unknown)) :charge-ids (ids matching)}
      (< 1 (count live)) {:verdict :possible-double-charge :charge-ids (ids live)}
      (= "settled" (:status (first live))) {:verdict :settled :charge-ids (ids live)}
      (seq live) {:verdict :authorized-not-posted :charge-ids (ids live)}
      (seq matching) {:verdict :denied :charge-ids (ids matching)}
      :else {:verdict :not-found-yet})))
