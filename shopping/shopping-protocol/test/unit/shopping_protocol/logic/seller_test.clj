(ns shopping-protocol.logic.seller-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.matchers :as m]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.logic.seller :as seller]))

(def ^:private thresholds {:min-sales 100 :min-stars 4.0 :prior-sales 1000})

(deftest many-sales-beat-a-perfect-rating-from-a-handful-of-sales
  (is (match? (m/equals [{:seller-name "Busy Shop" :flags []}
                         {:seller-name "Tiny Shop" :flags [:low-volume]}])
              (seller/ranking [{:seller-name "Tiny Shop" :sales 10 :stars 5.0}
                               {:seller-name "Busy Shop" :sales 25000 :stars 4.6}]
                              thresholds))))

(deftest the-site-itself-comes-first-then-official-stores
  (is (match? [{:seller-name "Site"} {:seller-name "Brand Official"} {:seller-name "Reseller"}]
              (seller/ranking [{:seller-name "Reseller" :sales 90000 :stars 4.9}
                               {:seller-name "Brand Official" :sales 500 :stars 4.5 :official-store? true}
                               {:seller-name "Site" :sales 0 :stars nil :site-itself? true}]
                              thresholds))))

(deftest a-poor-rating-goes-last-whatever-the-volume
  (is (match? [{:seller-name "Small Good"} {:seller-name "Huge Poor" :flags [:low-rating]}]
              (seller/ranking [{:seller-name "Huge Poor" :sales 90000 :stars 3.2}
                               {:seller-name "Small Good" :sales 150 :stars 4.4}]
                              thresholds))))

(deftest among-trusted-sellers-the-rating-is-weighed-by-sales-volume
  (is (match? [{:seller-name "C"} {:seller-name "B"} {:seller-name "A"}]
              (seller/ranking [{:seller-name "A" :sales 300 :stars 4.5}
                               {:seller-name "B" :sales 200 :stars 4.8}
                               {:seller-name "C" :sales 900 :stars 4.5}]
                              thresholds))))

(deftest a-long-record-beats-a-perfect-score-from-few-sales
  (is (match? [{:seller-name "Big" :flags []} {:seller-name "New100" :flags []}]
              (seller/ranking [{:seller-name "New100" :sales 100 :stars 5.0}
                               {:seller-name "Big" :sales 25000 :stars 4.9}]
                              thresholds))))

(deftest equal-weighted-ratings-are-ordered-by-sales
  (is (match? [{:seller-name "More"} {:seller-name "Fewer"}]
              (seller/ranking [{:seller-name "Fewer" :sales 500 :stars 4.0}
                               {:seller-name "More" :sales 800 :stars 4.0}]
                              thresholds))))

(deftest a-low-volume-flag-ranks-below-unflagged-sellers-whatever-the-rating
  (is (match? [{:seller-name "Steady" :flags []} {:seller-name "Newcomer" :flags [:low-volume]}]
              (seller/ranking [{:seller-name "Newcomer" :sales 99 :stars 5.0}
                               {:seller-name "Steady" :sales 100 :stars 4.0}]
                              thresholds))))

(deftest a-rating-at-the-minimum-is-not-low
  (is (match? [{:seller-name "At Minimum" :flags []}]
              (seller/ranking [{:seller-name "At Minimum" :sales 500 :stars 4.0}] thresholds))))

(deftest a-minimum-rating-with-decimals-pulls-ratings-toward-its-exact-value
  (is (match? [{:seller-name "Perfect"} {:seller-name "Long Record"}]
              (seller/ranking [{:seller-name "Long Record" :sales 3000 :stars 4.75}
                               {:seller-name "Perfect" :sales 1000 :stars 5.0}]
                              (assoc thresholds :min-stars 4.5)))))

(deftest sales-counts-past-two-billion-are-weighed-like-any-other
  (is (match? [{:seller-name "Better Rated"} {:seller-name "Busier"}]
              (seller/ranking [{:seller-name "Busier" :sales 5000000000 :stars 4.5}
                               {:seller-name "Better Rated" :sales 3000000000 :stars 4.9}]
                              (assoc thresholds :prior-sales 3000000000)))))

(deftest an-impossible-reputation-is-flagged-and-ranked-last
  (doseq [bad [{:sales 500 :stars 49.0} {:sales 500 :stars -1} {:sales 500 :stars 5.01} {:sales -3 :stars 4.8}
               {:sales "900" :stars 4.8} {:sales 900 :stars "4.8"} {:sales 900 :stars Double/NaN}]]
    (testing (pr-str bad)
      (is (match? [{:seller-name "Good"} {:seller-name "Poor" :flags [:low-rating]}
                   {:seller-name "Odd" :flags [:invalid-reputation]}]
                  (seller/ranking [(assoc bad :seller-name "Odd" :official-store? true)
                                   {:seller-name "Poor" :sales 90000 :stars 3.2}
                                   {:seller-name "Good" :sales 150 :stars 4.4}]
                                  thresholds))))))

(deftest non-finite-numbers-and-non-boolean-store-flags-are-an-invalid-reputation
  (doseq [bad [{:sales ##Inf :stars 4.8} {:sales ##NaN :stars 4.8} {:sales 900 :stars ##-Inf}
               {:sales 900 :stars 4.8 :official-store? "yes"} {:sales 900 :stars 4.8 :site-itself? 1}
               {:sales 900 :stars 4.8 :site-itself? "false"} {:site-itself? :yes}]]
    (testing (pr-str bad)
      (is (match? [{:seller-name "Good"} {:seller-name "Poor" :flags [:low-rating]}
                   {:seller-name "Odd" :flags [:invalid-reputation]}]
                  (seller/ranking [(assoc bad :seller-name "Odd")
                                   {:seller-name "Poor" :sales 90000 :stars 3.2}
                                   {:seller-name "Good" :sales 150 :stars 4.4}]
                                  thresholds))))))

(deftest sellers-with-impossible-numbers-keep-a-stable-order-at-the-end
  (is (match? [{:seller-name "Good"} {:seller-name "Odd 1"} {:seller-name "Odd 2"} {:seller-name "Odd 3"}]
              (seller/ranking [{:seller-name "Odd 1" :sales ##NaN :stars 4.0}
                               {:seller-name "Odd 2" :sales ##Inf :stars 4.9}
                               {:seller-name "Good" :sales 150 :stars 4.4}
                               {:seller-name "Odd 3" :sales 10 :stars 9}]
                              thresholds))))

(deftest explicit-false-store-flags-are-a-marketplace-seller
  (is (match? [{:seller-name "Official"} {:seller-name "Plain" :flags []}]
              (seller/ranking [{:seller-name "Plain" :sales 900 :stars 4.8 :site-itself? false :official-store? false}
                               {:seller-name "Official" :sales 150 :stars 4.4 :official-store? true}]
                              thresholds))))

(deftest reputation-at-the-edges-of-the-scale-is-valid
  (is (match? [{:seller-name "Top" :flags []} {:seller-name "Zero" :flags [:low-rating]}]
              (seller/ranking [{:seller-name "Zero" :sales 0 :stars 0}
                               {:seller-name "Top" :sales 100 :stars 5}]
                              thresholds))))

(deftest a-seller-without-reputation-data-is-flagged-unknown
  (is (match? [{:seller-name "Known"} {:seller-name "Mystery" :flags [:unknown-reputation]}]
              (seller/ranking [{:seller-name "Mystery"}
                               {:seller-name "Known" :sales 120 :stars 4.1}]
                              thresholds))))

(deftest an-impossible-number-beside-a-missing-one-is-an-invalid-reputation
  (doseq [bad [{:sales -1 :official-store? true} {:stars 9} {:stars "4.8"} {:sales ##NaN}]]
    (testing (pr-str bad)
      (is (match? [{:seller-name "Good"} {:seller-name "Mystery" :flags [:unknown-reputation]}
                   {:seller-name "Odd" :flags [:invalid-reputation]}]
                  (seller/ranking [(assoc bad :seller-name "Odd")
                                   {:seller-name "Mystery" :sales 900}
                                   {:seller-name "Good" :sales 150 :stars 4.4}]
                                  thresholds))))))

(deftest the-site-itself-with-an-impossible-number-is-an-invalid-reputation
  (is (match? [{:seller-name "Good"} {:seller-name "Site" :flags [:invalid-reputation]}]
              (seller/ranking [{:seller-name "Site" :site-itself? true :stars 49}
                               {:seller-name "Good" :sales 150 :stars 4.4}]
                              thresholds))))

(deftest decimal-ratings-never-break-the-weighed-rating
  (doseq [limits [(assoc thresholds :min-stars 4) (assoc thresholds :min-stars 4.0M) thresholds]]
    (testing (pr-str limits)
      (is (match? [{:seller-name "Busy"} {:seller-name "New" :flags [:low-volume]}]
                  (seller/ranking [{:seller-name "New" :sales 3 :stars 4.7M}
                                   {:seller-name "Busy" :sales 900 :stars 4.7M}]
                                  limits))))))
