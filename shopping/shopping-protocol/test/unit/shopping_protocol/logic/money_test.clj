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

(deftest a-float-is-read-by-its-plain-value-whatever-notation-it-prints-in
  (doseq [[value plain] [[1.0E7 "10000000"] [100000000.0 "100000000"] [1.0E29 "100000000000000000000000000000"]
                         [199.9 "199.9"] [0.000001 "0.000001"] [0.0 "0"]]]
    (testing (pr-str value)
      (is (true? (money/amount? value)))
      (is (= plain (str (money/decimal value))))))
  (doseq [value [1.0E30 0.30000000000000004 1.0E-7]]
    (testing (pr-str value)
      (is (false? (money/amount? value))))))

(deftest a-currency-is-trimmed-of-any-unicode-space-and-must-be-three-ascii-letters-before-capitals
  (doseq [[value code] [["\u00A0BRL\u00A0" "BRL"] ["\u2003brl\u3000" "BRL"] ["\tUsd\n" "USD"] ["\u202FJPY" "JPY"]]]
    (testing (pr-str value)
      (is (= code (money/checked-currency :currency value)))))
  (doseq [value ["\u00DFl" "\u017Frl" "BR\u0141" "\uFF22RL" "B RL" "BRL\u00A0X"]]
    (testing (pr-str value)
      (is (= {:reason :invalid-currency :field :currency}
             (try (money/checked-currency :currency value)
                  (catch clojure.lang.ExceptionInfo refusal (ex-data refusal))))))))

(deftest a-currency-is-put-in-capitals-the-same-way-in-every-default-locale
  (let [before (java.util.Locale/getDefault)]
    (java.util.Locale/setDefault (java.util.Locale/forLanguageTag "tr-TR"))
    (try
      (doseq [[value code] [["inr" "INR"] [" idr " "IDR"] ["Mxn" "MXN"]]]
        (testing value
          (is (= code (money/checked-currency :currency value)))
          (is (= code (money/currency-of value)))))
      (finally (java.util.Locale/setDefault before)))))
