(ns shopping-protocol.logic.seller-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.matchers :as m]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.logic.seller :as seller]))

(def ^:private thresholds {:min-sales 100 :min-stars 4.0})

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

(deftest among-trusted-sellers-the-better-rating-wins-and-volume-breaks-ties
  (is (match? [{:seller-name "B"} {:seller-name "C"} {:seller-name "A"}]
              (seller/ranking [{:seller-name "A" :sales 300 :stars 4.5}
                               {:seller-name "B" :sales 200 :stars 4.8}
                               {:seller-name "C" :sales 900 :stars 4.5}]
                              thresholds))))

(deftest a-seller-without-reputation-data-is-flagged-unknown
  (is (match? [{:seller-name "Known"} {:seller-name "Mystery" :flags [:unknown-reputation]}]
              (seller/ranking [{:seller-name "Mystery"}
                               {:seller-name "Known" :sales 120 :stars 4.1}]
                              thresholds))))
