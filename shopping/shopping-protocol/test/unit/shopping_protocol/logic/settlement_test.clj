(ns shopping-protocol.logic.settlement-test
  (:require [clojure.test :refer [deftest is]]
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
                                                    (charge "settled" "199.90" "2027-01-10T15:01:00Z")]))))

(deftest a-reversed-charge-does-not-count-as-paid
  (is (match? {:verdict :denied}
              (settlement/settlement-verdict order [(charge "reversed" "199.90" "2026-12-26T15:01:00Z")]))))

(deftest an-unknown-status-is-reported-not-guessed
  (is (match? {:verdict :unknown-status :statuses ["mystery"]}
              (settlement/settlement-verdict order [(charge "mystery" "199.90" "2026-12-26T15:01:00Z")]))))

(deftest an-unreadable-amount-is-refused
  (is (thrown? clojure.lang.ExceptionInfo
               (settlement/settlement-verdict order [(charge "settled" "R$ 199,90" "2026-12-26T15:01:00Z")]))))
