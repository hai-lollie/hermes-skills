(ns shopping-protocol.logic.money-test
  (:require [clojure.test :refer [deftest is testing]]
            [shopping-protocol.logic.money :as money]))

(deftest finite-decimal-amounts-are-amounts
  (doseq [value [199.90M 0.000001M 123456789012345678901234.123456M 1000000 199.9 1E+6M 0]]
    (testing (pr-str value)
      (is (true? (money/amount? value))))))

(deftest amounts-with-too-many-decimals-or-digits-are-refused
  (doseq [value [0.0000001M 1E-99999999M 1E+99999999M 1E+7M 1234567890123456789012345.1234567M
                 1234567890123456789012345678901N 1e300 1e-7 ##NaN ##Inf 1/3 "10" nil]]
    (testing (pr-str value)
      (is (false? (money/amount? value))))))

(deftest a-huge-exponent-is-refused-at-once
  (let [started (System/nanoTime)]
    (is (false? (money/amount? 1E-99999999M)))
    (is (> 2000 (quot (- (System/nanoTime) started) 1000000)))))
