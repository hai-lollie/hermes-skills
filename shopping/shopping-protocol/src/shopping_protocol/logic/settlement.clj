(ns shopping-protocol.logic.settlement
  (:require [clojure.string :as str])
  (:import [java.time Duration OffsetDateTime]
           [java.time.format DateTimeParseException]))

(def ^:private live-statuses #{"settled" "unsettled" "pending" "authorized"})

(def ^:private failed-statuses #{"denied" "canceled" "cancelled" "reversed"})

(def ^:private window-before (Duration/ofHours 1))

(def ^:private window-after (Duration/ofDays 7))

(def ^:private review-window-after (Duration/ofDays 30))

(def ^:private near-total-share 0.01M)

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
  "True when a charge falls from an hour before the order to the given span after it."
  [{:keys [placed-at]} span charge]
  (let [placed (moment :placed-at placed-at)
        at (moment :at (:at charge))]
    (not (or (.isBefore at (.minus placed window-before)) (.isAfter at (.plus placed span))))))

(defn- order-charge?
  "True when a charge has the order's total and currency and falls in the payment window."
  [order charge]
  (and (== (amount (:total order)) (amount (:amount charge))) (same-currency? order charge)
       (near-order? order window-after charge)))

(defn- reviewable?
  "True for a live charge in the order's currency inside the thirty-day review window."
  [order charge]
  (and (live-statuses (:status charge)) (same-currency? order charge) (near-order? order review-window-after charge)))

(defn- order-refund?
  "True when a live credit gives back the order's total inside the review window."
  [order charge]
  (and (reviewable? order charge) (== (- (amount (:total order))) (amount (:amount charge)))))

(defn- duplicate?
  "True when a live charge of the order's total falls inside the review window."
  [order charge]
  (and (reviewable? order charge) (== (amount (:total order)) (amount (:amount charge)))))

(defn- other-payment?
  "True for a live positive charge in the review window that is not the order's total."
  [order charge]
  (let [paid (amount (:amount charge))]
    (and (reviewable? order charge) (pos? paid) (not (== (amount (:total order)) paid)))))

(defn- lookalike?
  "True when a charge comes from the order's merchant or is within 1% of its total."
  [{:keys [merchant total]} {:keys [title] :as charge}]
  (let [total (amount total)]
    (or (and (string? merchant) (not (str/blank? merchant)) (string? title)
             (str/includes? (str/lower-case title) (str/lower-case merchant)))
        (<= (abs (- (amount (:amount charge)) total)) (* total near-total-share)))))

(defn- split-charges
  "Charges from one merchant title that together add up to the order's total."
  [{:keys [total]} charges]
  (->> charges
       (filter (comp string? :title))
       (group-by (comp str/lower-case :title))
       vals
       (filter #(and (< 1 (count %)) (== (amount total) (reduce + (map (comp amount :amount) %)))))
       (apply concat)))

(defn settlement-verdict
  "What the bank's charges say about an order: paid, pending, refunded, denied or doubled."
  [order charges]
  (let [matching (filterv #(order-charge? order %) charges)
        credits (filterv #(order-refund? order %) charges)
        duplicates (filterv #(duplicate? order %) charges)
        others (filterv #(other-payment? order %) charges)
        flagged (filterv (set (concat (filter #(lookalike? order %) others) (split-charges order others))) others)
        unknown (remove (into live-statuses failed-statuses) (map :status matching))
        live (filterv #(live-statuses (:status %)) matching)
        ids (fn [charges] (mapv :id charges))]
    (cond-> (cond
              (seq unknown) {:verdict :unknown-status :statuses (vec (distinct unknown)) :charge-ids (ids matching)}
              (or (< 1 (count duplicates)) (seq flagged))
              {:verdict :possible-double-charge :charge-ids (ids duplicates) :review-ids (ids flagged)}
              (seq credits) {:verdict :refunded :charge-ids (ids live)}
              (= "settled" (:status (first live))) {:verdict :settled :charge-ids (ids live)}
              (seq live) {:verdict :authorized-not-posted :charge-ids (ids live)}
              (seq matching) {:verdict :denied :charge-ids (ids matching)}
              :else {:verdict :not-found-yet})
      (seq credits) (assoc :credit-ids (ids credits)))))
