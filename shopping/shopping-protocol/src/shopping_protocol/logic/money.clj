(ns shopping-protocol.logic.money
  (:import [java.math RoundingMode]))

(defn amount?
  "True for a finite number that is not a ratio, so it becomes an exact decimal."
  [value]
  (and (number? value) (not (ratio? value)) (Double/isFinite (double value))))

(defn cents
  "Round an amount to cents, half up."
  [amount]
  (.setScale (bigdec amount) 2 RoundingMode/HALF_UP))
