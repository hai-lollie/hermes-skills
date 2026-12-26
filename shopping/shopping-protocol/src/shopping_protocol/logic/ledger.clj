(ns shopping-protocol.logic.ledger
  (:require [clojure.string :as str]
            [shopping-protocol.logic.money :as money])
  (:import [java.time OffsetDateTime YearMonth ZoneId]
           [java.time.format DateTimeParseException]))

(defn- refuse-entry
  "Throw for a purchase field the ledger cannot keep."
  [field]
  (throw (ex-info (str "Unusable purchase field: " (name field)) {:reason :invalid-purchase :field field})))

(defn- offset-time
  "Read an ISO time with offset, refusing anything else."
  [field text]
  (try
    (OffsetDateTime/parse (str text))
    (catch DateTimeParseException _ (refuse-entry field))))

(defn- refuse-unless-cents
  "Throw unless the amount is positive and exact to the cent."
  [amount]
  (when-not (money/whole-cents? amount)
    (throw (ex-info "The purchase amount is not a positive amount in whole cents"
                    {:reason :invalid-amount :field :amount}))))

(defn- local-month
  "The year and month of a time, seen in the given zone."
  [text zone]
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
         money/cents)))

(defn monthly-cap-verdict
  "Check a purchase against the card's monthly cap and what the ledger holds this month."
  [{:keys [ending max-spend-month max-spend-currency]} entries {:keys [amount currency]} now zone]
  (refuse-unless-cents amount)
  (cond
    (nil? max-spend-month) {:verdict :no-cap}
    (not= max-spend-currency currency) {:verdict :currency-mismatch :cap-currency max-spend-currency
                                        :purchase-currency currency}
    :else (let [spent (month-spent entries ending currency now zone)
                remaining (money/cents (- max-spend-month spent amount))]
            (if (neg? remaining)
              {:verdict :over-cap :spent spent :cap (money/cents max-spend-month) :over-by (money/cents (- remaining))}
              {:verdict :within-cap :spent spent :cap (money/cents max-spend-month) :remaining-after remaining}))))

(defn purchase-entry
  "The ledger line for a placed order: when, card, amount and site, nothing else."
  [{:keys [at card-ending amount currency site]}]
  (offset-time :at at)
  (when-not (and (string? card-ending) (re-matches #"\d{4}" card-ending)) (refuse-entry :card-ending))
  (refuse-unless-cents amount)
  (when-not (and (string? currency) (re-matches #"[A-Z]{3}" currency)) (refuse-entry :currency))
  (when-not (and (string? site) (not (str/blank? site))) (refuse-entry :site))
  {:at at :card-ending card-ending :amount (money/cents amount) :currency currency :site site})
