(ns shopping-protocol.logic.settlement-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.matchers :as m]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.logic.settlement :as settlement]))

(def ^:private order {:total 199.90M :placed-at "2026-12-26T12:00:00-03:00"})

(def ^:private paid {:id "paid" :status "settled" :amount "199.90" :at "2026-12-26T15:01:00Z"})

(defn- charge [status amount at]
  {:id (str status "-" amount "-" at) :status status :amount amount :at at})

(deftest one-settled-charge-of-the-order-total-means-paid
  (is (match? {:verdict :settled :charge-ids [string?]}
              (settlement/settlement-verdict order [(charge "settled" "199.90" "2026-12-26T15:01:00Z")
                                                    (charge "settled" "50.00" "2026-12-26T15:05:00Z")]))))

(deftest one-charge-listed-twice-counts-once
  (is (= {:verdict :settled :charge-ids ["paid"]} (settlement/settlement-verdict order [paid paid]))))

(deftest the-latest-record-of-a-charge-gives-its-status
  (let [pending (assoc paid :status "pending")
        posted (assoc paid :at "2026-12-27T10:00:00Z")]
    (is (match? {:verdict :settled :charge-ids ["paid"]} (settlement/settlement-verdict order [posted pending])))
    (is (match? {:verdict :authorized-not-posted}
                (settlement/settlement-verdict order [(assoc posted :status "pending") paid])))))

(deftest records-of-a-charge-at-the-same-time-keep-the-one-listed-last
  (is (match? {:verdict :settled} (settlement/settlement-verdict order [(assoc paid :status "pending") paid])))
  (is (match? {:verdict :authorized-not-posted}
              (settlement/settlement-verdict order [paid (assoc paid :status "pending")]))))

(deftest charges-without-an-id-are-never-merged
  (is (match? {:verdict :possible-double-charge}
              (settlement/settlement-verdict order [(dissoc paid :id) (dissoc paid :id)]))))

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
                  (settlement/settlement-verdict order [paid
                                                        {:id "near" :status "pending" :amount amount
                                                         :at "2026-12-27T15:01:00Z"}]))))))

(deftest the-flagged-charges-are-named-for-review
  (is (= {:verdict :possible-double-charge :charge-ids ["paid"] :review-ids ["near"]}
         (settlement/settlement-verdict order [paid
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

(deftest with-a-merchant-the-payment-and-the-refund-must-come-from-it
  (let [store-order (assoc order :merchant "Example Store")
        store-paid (assoc paid :title "EXAMPLE STORE*1")
        refund {:id "refund" :status "settled" :amount "-199.90" :at "2026-12-27T10:00:00Z" :title "Example Store"}]
    (is (match? {:verdict :settled :charge-ids ["paid"]} (settlement/settlement-verdict store-order [store-paid])))
    (is (match? {:verdict :not-found-yet}
                (settlement/settlement-verdict store-order [(assoc paid :title "Other Shop")])))
    (is (match? {:verdict :not-found-yet} (settlement/settlement-verdict store-order [paid])))
    (is (match? {:verdict :refunded :credit-ids ["refund"]}
                (settlement/settlement-verdict store-order [store-paid refund])))
    (is (match? {:verdict :settled :credit-ids m/absent}
                (settlement/settlement-verdict store-order [store-paid (assoc refund :title "Other Shop")])))
    (is (match? {:verdict :settled :credit-ids m/absent}
                (settlement/settlement-verdict store-order [store-paid (dissoc refund :title)])))))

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
              (settlement/settlement-verdict order [paid
                                                    {:id "refund" :status "settled" :amount "-199.90"
                                                     :at "2027-01-20T10:00:00Z"}]))))

(deftest a-reversed-charge-does-not-count-as-paid
  (is (match? {:verdict :denied}
              (settlement/settlement-verdict order [(charge "reversed" "199.90" "2026-12-26T15:01:00Z")]))))

(deftest an-unknown-status-is-reported-not-guessed
  (is (match? {:verdict :unknown-status :statuses ["mystery"]}
              (settlement/settlement-verdict order [(charge "mystery" "199.90" "2026-12-26T15:01:00Z")]))))

(deftest an-unreadable-amount-is-refused
  (doseq [amount ["R$ 199,90" ##NaN ##Inf 1/3 "NaN" nil]]
    (testing (pr-str amount)
      (is (match? {:reason :invalid-charge :field :amount}
                  (try (settlement/settlement-verdict order [(charge "settled" amount "2026-12-26T15:01:00Z")])
                       (catch clojure.lang.ExceptionInfo refusal (ex-data refusal))))))))

(deftest a-refund-of-the-order-total-is-never-a-payment
  (is (= {:verdict :refunded :charge-ids [] :credit-ids ["refund"]}
         (settlement/settlement-verdict order [{:id "refund" :status "settled" :amount "-199.90"
                                                :at "2026-12-26T15:01:00Z"}]))))

(deftest a-paid-order-that-was-refunded-is-reported-as-refunded
  (is (= {:verdict :refunded :charge-ids ["paid"] :credit-ids ["refund"]}
         (settlement/settlement-verdict order [paid
                                               {:id "refund" :status "settled" :amount "-199.90"
                                                :at "2026-12-27T10:00:00Z"}]))))

(deftest a-credit-that-has-not-settled-is-a-refund-still-pending
  (doseq [credit-status ["pending" "authorized" "unsettled" " Pending "]]
    (testing credit-status
      (is (= {:verdict :refund-pending :charge-ids ["paid"] :credit-ids ["refund"]}
             (settlement/settlement-verdict order [paid
                                                   {:id "refund" :status credit-status :amount "-199.90"
                                                    :at "2026-12-27T10:00:00Z"}]))))))

(deftest a-settled-credit-beside-a-pending-one-means-refunded
  (is (= {:verdict :refunded :charge-ids ["paid"] :credit-ids ["pending" "settled"]}
         (settlement/settlement-verdict order [paid
                                               {:id "pending" :status "pending" :amount "-199.90"
                                                :at "2026-12-27T10:00:00Z"}
                                               {:id "settled" :status "settled" :amount "-199.90"
                                                :at "2026-12-28T10:00:00Z"}]))))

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

(deftest currencies-and-statuses-are-compared-in-any-case
  (is (match? {:verdict :settled :charge-ids ["paid"]}
              (settlement/settlement-verdict (assoc order :currency "BRL")
                                             [(assoc paid :currency "brl" :status " SETTLED ")])))
  (is (match? {:verdict :authorized-not-posted}
              (settlement/settlement-verdict (assoc order :currency "brl")
                                             [(assoc paid :currency "BRL" :status "Pending")]))))

(deftest an-unknown-status-on-any-nearby-charge-is-reported
  (let [odd {:id "odd" :status "posted" :amount "35.00" :at "2027-01-10T10:00:00Z"}]
    (is (= {:verdict :unknown-status :statuses ["posted"] :charge-ids ["odd"]}
           (settlement/settlement-verdict order [paid odd])))
    (is (match? {:verdict :unknown-status :statuses [nil] :charge-ids ["odd"]}
                (settlement/settlement-verdict order [paid (dissoc odd :status)])))
    (is (match? {:verdict :settled}
                (settlement/settlement-verdict order [paid (assoc odd :at "2027-01-26T10:00:00Z")])))
    (is (match? {:verdict :settled}
                (settlement/settlement-verdict (assoc order :currency "BRL") [paid (assoc odd :currency "USD")])))))

(deftest merchant-names-match-without-accents-spacing-or-instalment-marks
  (let [store-order (assoc order :merchant "Exemplo  Lojã")]
    (doseq [title ["EXEMPLO LOJA*2" "Exemplo   Loja 2/3" "exemplo loja parcela 2" "EXEMPLO LOJÁ"]]
      (testing title
        (is (= {:verdict :possible-double-charge :charge-ids ["paid"] :review-ids ["extra"]}
               (settlement/settlement-verdict store-order [paid {:id "extra" :status "pending" :amount "35.00"
                                                                 :at "2026-12-28T10:00:00Z" :title title}])))))))

(defn- part
  "A live charge of one instalment of the order, with the given id, amount and statement title."
  [id amount title]
  {:id id :status "settled" :amount amount :at "2026-12-26T15:01:00Z" :title title})

(deftest instalments-with-numbered-titles-that-add-up-to-the-total-need-review
  (is (= {:verdict :possible-double-charge :charge-ids [] :review-ids ["1" "2" "3"]}
         (settlement/settlement-verdict order [(part "1" "66.63" "Example Store 1/3")
                                               (part "2" "66.63" "EXAMPLE  STORE 2/3")
                                               (part "3" "66.64" "Example Store parcela 3")]))))

(deftest some-charges-of-one-merchant-that-add-up-to-the-total-need-review
  (is (= {:verdict :possible-double-charge :charge-ids [] :review-ids ["a" "c"]}
         (settlement/settlement-verdict order [(part "a" "99.95" "Example Store") (part "b" "12.00" "Example Store")
                                               (part "c" "99.95" "Example Store")]))))

(deftest a-split-counts-up-to-six-charges
  (is (match? {:verdict :possible-double-charge :review-ids ["1" "2" "3" "4" "5" "6"]}
              (settlement/settlement-verdict order (conj (mapv #(part (str %) "33.30" "Shop") (range 1 6))
                                                         (part "6" "33.40" "Shop")))))
  (is (match? {:verdict :not-found-yet}
              (settlement/settlement-verdict order (conj (mapv #(part (str %) "28.50" "Shop") (range 1 7))
                                                         (part "7" "28.90" "Shop"))))))

(deftest a-merchant-with-more-than-twenty-other-charges-is-listed-whole-for-review
  (is (match? {:verdict :possible-double-charge :review-ids #(= 21 (count %))}
              (settlement/settlement-verdict order (mapv #(part (str %) "1.00" "Shop") (range 21)))))
  (is (match? {:verdict :not-found-yet}
              (settlement/settlement-verdict order (mapv #(part (str %) "1.00" "Shop") (range 20))))))

(deftest an-amount-with-a-huge-exponent-or-length-is-refused-at-once
  (let [started (System/nanoTime)]
    (doseq [amount ["1E-99999999" 1E-99999999M "1E+99999999" (apply str (repeat 100 "9")) "0.0000001"
                    (str (apply str (repeat 70 "0")) "1.00")]]
      (testing (subs (pr-str amount) 0 (min 20 (count (pr-str amount))))
        (is (match? {:reason :invalid-charge :field :amount}
                    (try (settlement/settlement-verdict order [(charge "settled" amount "2026-12-26T15:01:00Z")])
                         (catch clojure.lang.ExceptionInfo refusal (ex-data refusal)))))))
    (is (> 2000 (quot (- (System/nanoTime) started) 1000000)))))
