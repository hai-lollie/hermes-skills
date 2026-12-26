(ns shopping-protocol.logic.money
  (:require [shopping-protocol.logic.letter-case :as letter-case])
  (:import [java.math RoundingMode]))

(def ^:private max-scale 6)

(def ^:private max-digits 30)

(defn- bounded-decimal?
  "True for a decimal of at most six places, six zeros of exponent and thirty digits."
  [^BigDecimal value]
  (and (<= (abs (.scale value)) max-scale) (<= (.precision value) max-digits)))

(defn decimal
  "An amount as an exact decimal; a float by its shortest plain value, never in E form."
  [value]
  (if (float? value)
    (let [stripped (.stripTrailingZeros (bigdec value))]
      (.setScale stripped (max 0 (.scale stripped))))
    (bigdec value)))

(defn amount?
  "True for a finite, bounded number that is not a ratio, so it becomes an exact decimal."
  [value]
  (cond (decimal? value) (bounded-decimal? value)
        (float? value) (and (Double/isFinite value) (bounded-decimal? (decimal value)))
        :else (and (integer? value) (bounded-decimal? (bigdec value)))))

(defn cents
  "Round an amount to cents, half up."
  [amount]
  (.setScale (bigdec amount) 2 RoundingMode/HALF_UP))

(defn whole-cents?
  "True for a positive amount exact to the cent, at most thirty digits once in cents."
  [value]
  (and (amount? value) (pos? value) (<= (.scale (.stripTrailingZeros (bigdec value))) 2)
       (<= (.precision ^BigDecimal (cents value)) max-digits)))

(defn currency-code?
  "True for a currency written as exactly three capital letters, such as BRL."
  [value]
  (boolean (and (string? value) (re-matches #"[A-Z]{3}" value))))

(defn currency-of
  "A currency without surrounding spaces, in capitals, or nil unless three ASCII letters."
  [value]
  (when-let [[_ code] (when (string? value) (re-matches #"[\p{Z}\s]*([A-Za-z]{3})[\p{Z}\s]*" value))]
    (letter-case/upper code)))

(defn checked-currency
  "A currency without surrounding spaces, in capitals; refused unless three ASCII letters."
  [field value]
  (or (currency-of value)
      (throw (ex-info "The currency is not a three-letter code" {:reason :invalid-currency :field field}))))
