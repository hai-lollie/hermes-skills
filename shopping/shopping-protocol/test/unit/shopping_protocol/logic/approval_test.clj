(ns shopping-protocol.logic.approval-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.logic.approval :as approval]))

(def ^:private order
  {:item "Example Kettle 1.7 L (model EK-100)" :quantity 1 :seller "Example Store" :item-price 199.90M
   :shipping 0M :total 199.90M :arrival-date "2026-12-30" :address "Home" :card-ending "0000"
   :invoice-name "Example Buyer" :installments 1 :currency "BRL" :payment-method :credit-card :site "shop.example"})

(def ^:private asked {:asked-at "2026-12-26T10:00:00Z" :waiting-minutes 30})

(deftest an-explicit-yes-inside-the-window-approves-the-order
  (is (match? {:status :approved}
              (approval/approval-status (assoc asked :answer :yes :answered-at "2026-12-26T10:29:59Z")
                                        "2026-12-26T10:30:00Z")))
  (is (match? {:status :approved}
              (approval/approval-status (assoc asked :answer :yes :answered-at "2026-12-26T10:00:00Z")
                                        "2026-12-26T10:00:00Z"))))

(deftest the-window-counts-from-the-question-not-from-the-answer
  (is (match? {:status :expired}
              (approval/approval-status (assoc asked :answer :yes :answered-at "2026-12-26T10:20:00Z")
                                        "2026-12-26T10:30:01Z"))))

(deftest an-answer-before-the-question-or-after-now-is-refused
  (doseq [answered-at ["2026-12-26T09:59:59Z" "2026-12-26T10:06:01Z"]]
    (testing answered-at
      (is (= {:status :invalid-times}
             (approval/approval-status (assoc asked :answer :yes :answered-at answered-at)
                                       "2026-12-26T10:06:00Z"))))))

(deftest a-question-asked-after-now-is-refused
  (is (= {:status :invalid-times} (approval/approval-status asked "2026-12-26T09:59:59Z")))
  (is (= {:status :invalid-times}
         (approval/approval-status (assoc asked :answer :yes :answered-at "2026-12-26T10:01:00Z")
                                   "2026-12-26T09:59:59Z"))))

(deftest anything-but-yes-is-not-an-approval
  (doseq [answer [:no :edit :question :maybe]]
    (testing answer
      (is (match? {:status :not-approved :answer answer}
                  (approval/approval-status (assoc asked :answer answer :answered-at "2026-12-26T10:05:00Z")
                                            "2026-12-26T10:06:00Z"))))))

(deftest silence-inside-the-window-keeps-waiting-and-then-expires
  (is (match? {:status :waiting :minutes-left 10}
              (approval/approval-status asked "2026-12-26T10:20:00Z")))
  (is (match? {:status :expired}
              (approval/approval-status asked "2026-12-26T10:30:01Z"))))

(deftest a-yes-after-the-window-is-too-late
  (is (match? {:status :expired}
              (approval/approval-status (assoc asked :answer :yes :answered-at "2026-12-26T10:45:00Z")
                                        "2026-12-26T10:46:00Z"))))

(deftest an-approval-goes-stale-when-the-click-waits-longer-than-the-window
  (is (match? {:status :expired}
              (approval/approval-status (assoc asked :answer :yes :answered-at "2026-12-26T10:10:00Z")
                                        "2026-12-26T10:40:01Z"))))

(deftest the-window-defaults-to-thirty-minutes
  (is (match? {:status :waiting :minutes-left 1}
              (approval/approval-status (dissoc asked :waiting-minutes) "2026-12-26T10:29:00Z"))))

(deftest unchanged-orders-have-no-changes
  (is (= [] (approval/order-changes order (assoc order :total 199.9M)))))

(deftest every-changed-order-field-is-named
  (is (= [:seller :total :arrival-date]
         (approval/order-changes order (assoc order :seller "Other Store" :total 209.90M :arrival-date "2027-01-05")))))

(deftest a-field-missing-from-the-current-order-counts-as-changed
  (is (= [:card-ending] (approval/order-changes order (dissoc order :card-ending)))))

(deftest the-currency-and-payment-method-are-part-of-the-approved-order
  (is (match? {:click? false :reason :incomplete-order :missing [:currency :payment-method]}
              (approval/final-click-verdict {:status :approved} (dissoc order :currency :payment-method)
                                            (dissoc order :currency :payment-method))))
  (is (= [:currency :payment-method]
         (approval/order-changes order (assoc order :currency "USD" :payment-method :pix)))))

(deftest a-key-only-one-order-has-counts-as-changed
  (is (= [:coupon :gift-wrap]
         (approval/order-changes (assoc order :coupon "EXAMPLE10") (assoc order :gift-wrap true)))))

(deftest extra-keys-compare-numbers-by-amount
  (is (= [] (approval/order-changes (assoc order :discount 10M) (assoc order :discount 10.0)))))

(deftest a-number-shown-as-text-counts-as-changed
  (is (= [:total] (approval/order-changes order (assoc order :total "199.90"))))
  (is (= [:total] (approval/order-changes (assoc order :total "199.90") order))))

(deftest an-extra-key-that-changed-stops-the-click
  (is (match? {:click? false :reason :ask-again :changed [:total :protection-plan]}
              (approval/final-click-verdict {:status :approved} order
                                            (assoc order :total 250M :protection-plan "12 months")))))

(deftest the-final-click-needs-an-approval-and-an-unchanged-order
  (is (match? {:click? true}
              (approval/final-click-verdict {:status :approved} order order)))
  (is (match? {:click? false :reason :ask-again :changed [:total]}
              (approval/final-click-verdict {:status :approved} order (assoc order :total 250M))))
  (is (match? {:click? false :reason :not-approved}
              (approval/final-click-verdict {:status :waiting} order order))))

(deftest an-approval-that-did-not-show-every-order-field-is-incomplete
  (is (match? {:click? false :reason :incomplete-order :missing [:shipping :invoice-name]}
              (approval/final-click-verdict {:status :approved} (dissoc order :shipping :invoice-name)
                                            (dissoc order :shipping :invoice-name)))))

(deftest the-site-is-part-of-the-approved-order
  (is (match? {:click? false :reason :incomplete-order :missing [:site]}
              (approval/final-click-verdict {:status :approved} (dissoc order :site) (dissoc order :site))))
  (is (= [:site] (approval/order-changes order (assoc order :site "other.example")))))

(deftest a-false-blank-or-non-finite-field-is-missing-from-the-approved-order
  (doseq [[field value] [[:total false] [:invoice-name "  "] [:invoice-name ""] [:shipping ##NaN] [:total ##Inf]
                         [:installments ##-Inf]]]
    (testing (pr-str field value)
      (is (match? {:click? false :reason :incomplete-order :missing [field]}
                  (approval/final-click-verdict {:status :approved} (assoc order field value)
                                                (assoc order field value)))))))

(deftest zero-and-other-present-values-are-not-missing
  (is (match? {:click? true}
              (approval/final-click-verdict {:status :approved} (assoc order :shipping 0 :installments 1/1)
                                            (assoc order :shipping 0 :installments 1/1)))))

(deftest unreadable-times-are-refused
  (is (thrown-with-msg? clojure.lang.ExceptionInfo #"time"
                        (approval/approval-status (assoc asked :asked-at "yesterday") "2026-12-26T10:00:00Z"))))
