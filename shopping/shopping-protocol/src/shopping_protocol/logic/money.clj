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

(defn cents
  "Round an amount to cents, half up."
  [amount]
  (.setScale (bigdec amount) 2 RoundingMode/HALF_UP))
