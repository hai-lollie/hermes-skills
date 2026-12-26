(ns shopping-protocol.logic.settlement
  (:require [clojure.string :as str]
            [shopping-protocol.logic.money :as money])
  (:import [java.text Normalizer Normalizer$Form]
           [java.time Duration OffsetDateTime]
           [java.time.format DateTimeParseException]))

(def ^:private live-statuses #{"settled" "unsettled" "pending" "authorized"})

(def ^:private failed-statuses #{"denied" "canceled" "cancelled" "reversed"})

(def ^:private window-before (Duration/ofHours 1))

(def ^:private window-after (Duration/ofDays 7))

(def ^:private review-window-after (Duration/ofDays 30))

(def ^:private near-total-share 0.01M)

(def ^:private known-statuses (into live-statuses failed-statuses))

(def ^:private max-split 6)

(def ^:private max-split-group 20)

(def ^:private max-amount-text 64)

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
  "A signed charge amount given as a number or a short decimal string; negative is a credit."
  [value]
  (let [parsed (try (when-not (and (string? value) (< max-amount-text (count value))) (bigdec value))
                    (catch Exception _ nil))]
    (if (money/amount? parsed) parsed (refuse :amount value))))

(defn- status
  "A charge's status in lower case without surrounding spaces; nil unless it is text."
  [{value :status}]
  (when (string? value) (str/lower-case (str/trim value))))

(defn- currency-code
  "A currency named in upper case, so brl and BRL are the same."
  [value]
  (if (string? value) (str/upper-case value) value))

(defn- same-currency?
  "True unless the order and the charge name different currencies, ignoring letter case."
  [order charge]
  (let [ordered (currency-code (:currency order))
        charged (currency-code (:currency charge))]
    (or (nil? ordered) (nil? charged) (= ordered charged))))

(defn- near-order?
  "True when a charge falls from an hour before the order to the given span after it."
  [{:keys [placed-at]} span charge]
  (let [placed (moment :placed-at placed-at)
        at (moment :at (:at charge))]
    (not (or (.isBefore at (.minus placed window-before)) (.isAfter at (.plus placed span))))))

(defn- merchant-text
  "A merchant name or title in lower case without accents, extra spaces or instalment marks."
  [text]
  (-> (Normalizer/normalize ^String text Normalizer$Form/NFKD)
      (str/replace #"\p{M}" "")
      str/lower-case
      (str/replace #"\s+" " ")
      (str/replace #"\s*(?:\*\s*\d+|\s\d+\s*/\s*\d+|\sparcela\s\d+(?:\s*(?:/|de)\s*\d+)?)\s*$" "")
      str/trim))

(defn- named?
  "True for text that is not blank."
  [value]
  (and (string? value) (not (str/blank? value))))

(defn- merchant-name
  "The order's comparable merchant, or nil unless it keeps three characters and a letter."
  [{:keys [merchant]}]
  (when (string? merchant)
    (let [comparable (merchant-text merchant)]
      (when (and (<= 3 (count comparable)) (re-find #"\p{L}" comparable))
        comparable))))

(defn- from-merchant?
  "True when the order names a merchant and the charge's title contains it."
  [order {:keys [title]}]
  (let [merchant (merchant-name order)]
    (boolean (and merchant (string? title) (str/includes? (merchant-text title) merchant)))))

(defn- merchant-fits?
  "True when the order names no merchant or the charge comes from it."
  [order charge]
  (or (nil? (merchant-name order)) (from-merchant? order charge)))

(defn- order-charge?
  "True when a charge has the order's total and currency and falls in the payment window."
  [order charge]
  (and (== (amount (:total order)) (amount (:amount charge))) (same-currency? order charge)
       (merchant-fits? order charge) (near-order? order window-after charge)))

(defn- nearby?
  "True for a charge in the order's currency inside the thirty-day review window."
  [order charge]
  (and (same-currency? order charge) (near-order? order review-window-after charge)))

(defn- reviewable?
  "True for a live charge in the order's currency inside the thirty-day review window."
  [order charge]
  (and (live-statuses (status charge)) (nearby? order charge)))

(defn- order-refund?
  "True when a live credit gives back the order's total inside the review window."
  [order charge]
  (and (reviewable? order charge) (== (- (amount (:total order))) (amount (:amount charge)))
       (merchant-fits? order charge)))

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
  [order charge]
  (let [total (amount (:total order))]
    (or (from-merchant? order charge)
        (<= (abs (- (amount (:amount charge)) total)) (* total near-total-share)))))

(defn- splits
  "Every combination of up to six charges, in order, whose amounts add up to the total."
  [total charges]
  (letfn [(grow [chosen sum remaining]
            (concat (when (== sum total) [chosen])
                    (when (< (count chosen) max-split)
                      (mapcat #(grow (conj chosen (first %)) (+ sum (amount (:amount (first %)))) (rest %))
                              (take-while seq (iterate rest remaining))))))]
    (grow [] 0M charges)))

(defn- split-charges
  "Charges of one title of which up to six add up to the total; a group over twenty whole."
  [{:keys [total]} charges]
  (->> charges
       (filter (comp string? :title))
       (group-by (comp merchant-text :title))
       vals
       (mapcat #(if (< max-split-group (count %)) % (apply concat (splits (amount total) %))))))

(defn- latest-records
  "Each charge id's latest record, the later listed on a tie, and every id-less charge."
  [charges]
  (let [indexed (map-indexed vector charges)
        latest (->> indexed
                    (filter (comp some? :id second))
                    (group-by (comp :id second))
                    vals
                    (map #(first (last (sort-by (fn [[_ charge]] (moment :at (:at charge))) %))))
                    set)]
    (vec (keep (fn [[index charge]] (when (or (nil? (:id charge)) (latest index)) charge)) indexed))))

(defn- ambiguity
  "Why a paid or refunded verdict is unsure: a missing currency or merchant, else nil."
  [order candidates]
  (cond
    (not-every? (comp named? :currency) (cons order candidates)) :missing-currency
    (nil? (merchant-name order)) :missing-merchant))

(defn settlement-verdict
  "The bank's verdict on an order: paid, pending, refunded, denied, doubled or ambiguous."
  [order listed-charges]
  (let [charges (latest-records listed-charges)
        matching (filterv #(order-charge? order %) charges)
        credits (filterv #(order-refund? order %) charges)
        duplicates (filterv #(duplicate? order %) charges)
        others (filterv #(other-payment? order %) charges)
        flagged (filterv (set (concat (filter #(lookalike? order %) others) (split-charges order others))) others)
        unknown (filterv #(and (not (known-statuses (status %))) (nearby? order %)) charges)
        live (filterv #(live-statuses (status %)) matching)
        ids (fn [charges] (mapv :id charges))
        verdict (cond-> (cond
                          (seq unknown) {:verdict :unknown-status :statuses (vec (distinct (map status unknown)))
                                         :charge-ids (ids unknown)}
                          (or (< 1 (count duplicates)) (seq flagged))
                          {:verdict :possible-double-charge :charge-ids (ids duplicates) :review-ids (ids flagged)}
                          (some #(= "settled" (status %)) credits) {:verdict :refunded :charge-ids (ids live)}
                          (seq credits) {:verdict :refund-pending :charge-ids (ids live)}
                          (= "settled" (status (first live))) {:verdict :settled :charge-ids (ids live)}
                          (seq live) {:verdict :authorized-not-posted :charge-ids (ids live)}
                          (seq matching) {:verdict :denied :charge-ids (ids matching)}
                          :else {:verdict :not-found-yet})
                  (seq credits) (assoc :credit-ids (ids credits)))
        reason (when (#{:settled :refunded} (:verdict verdict)) (ambiguity order (concat live credits)))]
    (cond-> verdict
      reason (assoc :verdict :ambiguous :reason reason))))
