(ns shopping-protocol.logic.settlement-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.matchers :as m]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.logic.settlement :as settlement]))

(def ^:private order {:total 199.90M :placed-at "2026-12-26T12:00:00-03:00"})

(defn- charge [status amount at]
  {:id (str status "-" amount "-" at) :status status :amount amount :at at})

(deftest one-settled-charge-of-the-order-total-means-paid
  (is (match? {:verdict :settled :charge-ids [string?]}
              (settlement/settlement-verdict order [(charge "settled" "199.90" "2026-12-26T15:01:00Z")
                                                    (charge "settled" "50.00" "2026-12-26T15:05:00Z")]))))

(deftest an-unsettled-charge-is-authorized-but-not-posted
  (is (match? {:verdict :authorized-not-posted}
              (settlement/settlement-verdict order [(charge "unsettled" "199.9" "2026-12-26T15:01:00Z")]))))

(deftest only-denied-attempts-mean-nothing-was-charged
  (is (match? {:verdict :denied}
              (settlement/settlement-verdict order [(charge "denied" "199.90" "2026-12-26T15:01:00Z")
                                                    (charge "canceled" "199.90" "2026-12-26T15:02:00Z")]))))

(deftest two-live-charges-of-the-same-total-may-be-a-double-charge
  (is (match? {:verdict :possible-double-charge :charge-ids [string? string?]}
              (settlement/settlement-verdict order [(charge "settled" "199.90" "2026-12-26T15:01:00Z")
                                                    (charge "unsettled" "199.90" "2026-12-26T15:09:00Z")]))))

(deftest charges-far-from-the-order-time-are-other-purchases
  (is (match? {:verdict :not-found-yet}
              (settlement/settlement-verdict order [(charge "settled" "199.90" "2026-12-20T15:01:00Z")
                                                    (charge "settled" "199.90" "2027-01-25T15:00:01Z")]))))

(deftest the-payment-is-looked-for-from-an-hour-before-to-a-week-after-the-order
  (doseq [[at verdict] [["2026-12-26T14:00:00Z" :settled] ["2026-12-26T13:59:59Z" :not-found-yet]
                        ["2027-01-02T15:00:00Z" :settled] ["2027-01-02T15:00:01Z" :not-found-yet]]]
    (testing at
      (is (match? {:verdict verdict} (settlement/settlement-verdict order [(charge "settled" "199.90" at)]))))))

(deftest a-second-charge-of-the-total-within-thirty-days-may-be-a-double-charge
  (doseq [[at verdict] [["2027-01-25T15:00:00Z" :possible-double-charge] ["2027-01-25T15:00:01Z" :settled]]]
    (testing at
      (is (match? {:verdict verdict}
                  (settlement/settlement-verdict order [(charge "settled" "199.90" "2026-12-26T15:01:00Z")
                                                        (charge "settled" "199.90" at)]))))))

(deftest another-live-charge-near-the-total-needs-review
  (doseq [[amount verdict] [["201.899" :possible-double-charge] ["197.901" :possible-double-charge]
                            ["201.90" :settled] ["197.89" :settled]]]
    (testing amount
      (is (match? {:verdict verdict}
                  (settlement/settlement-verdict order [{:id "paid" :status "settled" :amount "199.90"
                                                         :at "2026-12-26T15:01:00Z"}
                                                        {:id "near" :status "pending" :amount amount
                                                         :at "2026-12-27T15:01:00Z"}]))))))

(deftest the-flagged-charges-are-named-for-review
  (is (= {:verdict :possible-double-charge :charge-ids ["paid"] :review-ids ["near"]}
         (settlement/settlement-verdict order [{:id "paid" :status "settled" :amount "199.90" :at "2026-12-26T15:01:00Z"}
                                               {:id "near" :status "pending" :amount "200.50"
                                                :at "2026-12-27T15:01:00Z"}]))))

(deftest another-live-charge-from-the-same-merchant-needs-review
  (let [store-order (assoc order :merchant "Example Store")
        paid {:id "paid" :status "settled" :amount "199.90" :at "2026-12-26T15:01:00Z" :title "EXAMPLE STORE*ORDER"}
        extra {:id "extra" :status "pending" :amount "35.00" :at "2026-12-28T10:00:00Z"
               :title "Example Store Marketplace"}]
    (is (= {:verdict :possible-double-charge :charge-ids ["paid"] :review-ids ["extra"]}
           (settlement/settlement-verdict store-order [paid extra])))
    (is (match? {:verdict :settled} (settlement/settlement-verdict store-order [paid (assoc extra :status "denied")])))
    (is (match? {:verdict :settled}
                (settlement/settlement-verdict store-order [paid (assoc extra :title "Other Shop")])))
    (is (match? {:verdict :settled} (settlement/settlement-verdict store-order [paid (dissoc extra :title)])))
    (is (match? {:verdict :settled} (settlement/settlement-verdict order [paid extra])))))

(deftest live-charges-from-one-merchant-that-add-up-to-the-total-need-review
  (let [half {:status "settled" :amount "99.95" :at "2026-12-26T15:01:00Z" :title "Example Store"}]
    (is (= {:verdict :possible-double-charge :charge-ids [] :review-ids ["one" "two"]}
           (settlement/settlement-verdict order [(assoc half :id "one")
                                                 (assoc half :id "two" :title "EXAMPLE STORE" :status "pending")])))
    (is (match? {:verdict :not-found-yet}
                (settlement/settlement-verdict order [(assoc half :id "one")
                                                      (assoc half :id "two" :title "Other Shop")])))
    (is (match? {:verdict :not-found-yet}
                (settlement/settlement-verdict order [(assoc half :id "one")
                                                      (assoc half :id "two" :amount "50.00")])))
    (is (match? {:verdict :not-found-yet}
                (settlement/settlement-verdict order [(dissoc (assoc half :id "one") :title)
                                                      (dissoc (assoc half :id "two") :title)])))))

(deftest a-refund-later-in-the-month-is-still-reported
  (is (match? {:verdict :refunded :credit-ids ["refund"]}
              (settlement/settlement-verdict order [{:id "paid" :status "settled" :amount "199.90"
                                                     :at "2026-12-26T15:01:00Z"}
                                                    {:id "refund" :status "settled" :amount "-199.90"
                                                     :at "2027-01-20T10:00:00Z"}]))))

(deftest a-reversed-charge-does-not-count-as-paid
  (is (match? {:verdict :denied}
              (settlement/settlement-verdict order [(charge "reversed" "199.90" "2026-12-26T15:01:00Z")]))))

(deftest an-unknown-status-is-reported-not-guessed
  (is (match? {:verdict :unknown-status :statuses ["mystery"]}
              (settlement/settlement-verdict order [(charge "mystery" "199.90" "2026-12-26T15:01:00Z")]))))

(deftest an-unreadable-amount-is-refused
  (is (thrown? clojure.lang.ExceptionInfo
               (settlement/settlement-verdict order [(charge "settled" "R$ 199,90" "2026-12-26T15:01:00Z")]))))

(deftest a-refund-of-the-order-total-is-never-a-payment
  (is (= {:verdict :refunded :charge-ids [] :credit-ids ["refund"]}
         (settlement/settlement-verdict order [{:id "refund" :status "settled" :amount "-199.90"
                                                :at "2026-12-26T15:01:00Z"}]))))

(deftest a-paid-order-that-was-refunded-is-reported-as-refunded
  (is (= {:verdict :refunded :charge-ids ["paid"] :credit-ids ["refund"]}
         (settlement/settlement-verdict order [{:id "paid" :status "settled" :amount "199.90" :at "2026-12-26T15:01:00Z"}
                                               {:id "refund" :status "pending" :amount "-199.90"
                                                :at "2026-12-27T10:00:00Z"}]))))

(deftest a-smaller-credit-is-not-a-refund-of-the-order
  (is (match? {:verdict :settled :credit-ids m/absent}
              (settlement/settlement-verdict order [(charge "settled" "199.90" "2026-12-26T15:01:00Z")
                                                    (charge "settled" "-50.00" "2026-12-26T15:05:00Z")]))))

(deftest a-charge-in-another-currency-is-not-the-order
  (let [brl-order (assoc order :currency "BRL")]
    (is (match? {:verdict :not-found-yet}
                (settlement/settlement-verdict brl-order [(assoc (charge "settled" "199.90" "2026-12-26T15:01:00Z")
                                                                 :currency "USD")])))
    (is (match? {:verdict :settled}
                (settlement/settlement-verdict brl-order [(assoc (charge "settled" "199.90" "2026-12-26T15:01:00Z")
                                                                 :currency "BRL")])))
    (is (match? {:verdict :settled}
                (settlement/settlement-verdict brl-order [(charge "settled" "199.90" "2026-12-26T15:01:00Z")])))
    (is (match? {:verdict :settled}
                (settlement/settlement-verdict order [(assoc (charge "settled" "199.90" "2026-12-26T15:01:00Z")
                                                             :currency "USD")])))))
