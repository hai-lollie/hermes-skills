(ns shopping-protocol.logic.ledger
  (:require [clojure.string :as str])
  (:import [java.time OffsetDateTime YearMonth ZoneId]
           [java.time.format DateTimeParseException]))

(def ^:private cents 2)

(defn- money [amount]
  (.setScale (bigdec amount) cents java.math.RoundingMode/HALF_UP))

(defn- refuse-entry! [field]
  (throw (ex-info (str "Unusable purchase field: " (name field)) {:reason :invalid-purchase :field field})))

(defn- offset-time [field text]
  (try
    (OffsetDateTime/parse (str text))
    (catch DateTimeParseException _ (refuse-entry! field))))

(defn- local-month [text zone]
  (YearMonth/from (.atZoneSameInstant (offset-time :at text) (ZoneId/of zone))))

(defn month-spent
  "What this card spent in this currency during the local month that contains now."
  [entries card-ending currency now zone]
  (let [month (local-month now zone)]
    (->> entries
         (filter #(and (= card-ending (:card-ending %)) (= currency (:currency %))))
         (filter #(= month (local-month (:at %) zone)))
         (map :amount)
         (reduce + 0M)
         money)))

(defn monthly-cap-verdict
  "Check a purchase against the card's monthly cap, counting what the ledger already holds for this month."
  [{:keys [ending max-spend-month max-spend-currency]} entries {:keys [amount currency]} now zone]
  (cond
    (nil? max-spend-month) {:verdict :no-cap}
    (not= max-spend-currency currency) {:verdict :currency-mismatch :cap-currency max-spend-currency
                                        :purchase-currency currency}
    :else (let [spent (month-spent entries ending currency now zone)
                remaining (money (- max-spend-month spent amount))]
            (if (neg? remaining)
              {:verdict :over-cap :spent spent :cap (money max-spend-month) :over-by (money (- remaining))}
              {:verdict :within-cap :spent spent :cap (money max-spend-month) :remaining-after remaining}))))

(defn purchase-entry
  "The ledger line for a placed order: when, which card, how much, which site. Nothing else is kept."
  [{:keys [at card-ending amount currency site]}]
  (offset-time :at at)
  (when-not (and (string? card-ending) (re-matches #"\d{4}" card-ending)) (refuse-entry! :card-ending))
  (when-not (and (number? amount) (pos? amount)) (refuse-entry! :amount))
  (when-not (and (string? currency) (re-matches #"[A-Z]{3}" currency)) (refuse-entry! :currency))
  (when (str/blank? site) (refuse-entry! :site))
  {:at at :card-ending card-ending :amount (money amount) :currency currency :site site})
