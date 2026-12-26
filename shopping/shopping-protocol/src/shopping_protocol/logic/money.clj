(ns shopping-protocol.logic.money
  (:import [java.math RoundingMode]))

(def ^:private max-scale 6)

(def ^:private max-digits 30)

(defn- bounded-decimal?
  "True for a decimal of at most six places, six zeros of exponent and thirty digits."
  [^BigDecimal value]
  (and (<= (abs (.scale value)) max-scale) (<= (.precision value) max-digits)))

(defn amount?
  "True for a finite, bounded number that is not a ratio, so it becomes an exact decimal."
  [value]
  (cond (decimal? value) (bounded-decimal? value)
        (float? value) (and (Double/isFinite value) (bounded-decimal? (bigdec value)))
        :else (and (integer? value) (bounded-decimal? (bigdec value)))))

(defn whole-cents?
  "True for a positive amount with at most two decimal places once trailing zeros go."
  [value]
  (and (amount? value) (pos? value) (<= (.scale (.stripTrailingZeros (bigdec value))) 2)))

(defn cents
  "Round an amount to cents, half up."
  [amount]
  (.setScale (bigdec amount) 2 RoundingMode/HALF_UP))

(defn currency-code?
  "True for a currency written as exactly three capital letters, such as BRL."
  [value]
  (boolean (and (string? value) (re-matches #"[A-Z]{3}" value))))

(defn checked-currency
  "The currency when it is three capital letters, else a refusal naming its field."
  [field value]
  (if (currency-code? value)
    value
    (throw (ex-info "The currency is not a three-letter code" {:reason :invalid-currency :field field}))))
