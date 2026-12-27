(ns shopping-protocol.logic.settlement-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.matchers :as m]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.logic.settlement :as settlement]))

(def ^:private order {:total 199.90M :placed-at "2026-12-26T12:00:00-03:00" :currency "BRL" :merchant "Example Store"})

(def ^:private paid
  {:id "paid" :status "settled" :amount "199.90" :at "2026-12-26T15:01:00Z" :currency "BRL" :title "EXAMPLE STORE"})

(defn- charge
  "A charge in BRL from the order's merchant, its id made of its status, amount and time."
  [status amount at]
  {:id (str status "-" amount "-" at) :status status :amount amount :at at :currency "BRL" :title "Example Store"})

(deftest one-settled-charge-of-the-order-total-means-paid
  (is (match? {:verdict :settled :charge-ids [string?]}
              (settlement/settlement-verdict order [(charge "settled" "199.90" "2026-12-26T15:01:00Z")
                                                    (assoc (charge "settled" "50.00" "2026-12-26T15:05:00Z")
                                                           :title "Other Shop")]))))

(deftest one-charge-listed-twice-counts-once
  (is (= {:verdict :settled :charge-ids ["paid"]} (settlement/settlement-verdict order [paid paid]))))

(deftest a-settled-record-of-a-charge-outranks-a-pending-one-whatever-their-times-or-order
  (let [later "2026-12-27T10:00:00Z"]
    (doseq [[case-name records] [["settled later" [(assoc paid :status "pending") (assoc paid :at later)]]
                                 ["settled earlier" [paid (assoc paid :status "pending" :at later)]]
                                 ["same time, settled first" [paid (assoc paid :status "pending")]]
                                 ["same time, settled last" [(assoc paid :status "pending") paid]]]]
      (testing case-name
        (is (= {:verdict :settled :charge-ids ["paid"]} (settlement/settlement-verdict order records)))))))

(deftest a-charge-seen-in-the-window-keeps-its-order-when-it-settles-after-the-window
  (let [settled-later (assoc paid :at "2027-01-03T15:01:00Z")
        seen-in-window (assoc paid :status "pending")]
    (doseq [records [[seen-in-window settled-later] [settled-later seen-in-window]]]
      (testing (pr-str (map :status records))
        (is (= {:verdict :settled :charge-ids ["paid"]} (settlement/settlement-verdict order records)))))))

(deftest a-failed-record-of-a-charge-outranks-the-others-only-when-it-is-later
  (let [later "2026-12-27T10:00:00Z"
        earlier "2026-12-26T15:00:00Z"]
    (doseq [[case-name records verdict]
            [["reversed later" [paid (assoc paid :status "reversed" :at later)] :denied]
             ["reversed later, listed first" [(assoc paid :status "reversed" :at later) paid] :denied]
             ["reversed earlier" [(assoc paid :status "reversed" :at earlier) paid] :settled]
             ["reversed earlier, listed last" [paid (assoc paid :status "reversed" :at earlier)] :settled]
             ["canceled after pending" [(assoc paid :status "pending") (assoc paid :status "canceled" :at later)]
              :denied]
             ["pending after canceled" [(assoc paid :status "canceled") (assoc paid :status "pending" :at later)]
              :authorized-not-posted]]]
      (testing case-name
        (is (match? {:verdict verdict :charge-ids ["paid"]} (settlement/settlement-verdict order records)))))))

(deftest a-failed-and-a-live-record-of-a-charge-at-the-same-time-are-conflicting
  (doseq [records [[paid (assoc paid :status "reversed")] [(assoc paid :status "reversed") paid]
                   [(assoc paid :status "denied") (assoc paid :status "pending")]]]
    (testing (pr-str (map :status records))
      (is (= {:verdict :conflicting-records :ids ["paid"]} (settlement/settlement-verdict order records))))))

(deftest records-of-one-charge-with-the-same-kind-of-status-count-once
  (is (= {:verdict :denied :charge-ids ["paid"]}
         (settlement/settlement-verdict order [(assoc paid :status "denied")
                                               (assoc paid :status "canceled" :at "2026-12-27T10:00:00Z")])))
  (is (= {:verdict :authorized-not-posted :charge-ids ["paid"]}
         (settlement/settlement-verdict order [(assoc paid :status "pending") (assoc paid :status "authorized")]))))

(deftest charges-without-an-id-are-never-merged
  (is (match? {:verdict :possible-double-charge}
              (settlement/settlement-verdict order [(dissoc paid :id) (dissoc paid :id)]))))

(deftest charges-with-a-blank-or-non-text-id-are-never-merged
  (doseq [id [" " "" 42 :paid]]
    (testing (pr-str id)
      (is (match? {:verdict :possible-double-charge}
                  (settlement/settlement-verdict order [(assoc paid :id id) (assoc paid :id id)]))))))

(deftest records-of-one-charge-that-disagree-on-what-was-charged-make-the-whole-check-conflicting
  (doseq [[field value] [[:amount "199.91"] [:amount "-199.90"] [:currency "USD"] [:currency nil]
                         [:title "Other Shop"] [:title nil]]]
    (testing (pr-str field value)
      (is (= {:verdict :conflicting-records :ids ["paid"]}
             (settlement/settlement-verdict order [paid (assoc paid field value)])))))
  (is (= {:verdict :conflicting-records :ids ["a" "b"]}
         (settlement/settlement-verdict order [(assoc paid :id "a") (assoc paid :id "good" :amount "-5.00")
                                               (assoc paid :id "b") (assoc paid :id "b" :amount "1.00")
                                               (assoc paid :id "a" :title "Other Shop")]))))

(deftest records-of-one-charge-written-differently-still-agree
  (is (= {:verdict :settled :charge-ids ["paid"]}
         (settlement/settlement-verdict order [paid (assoc paid :amount 199.9M :currency " brl" :title "Example  store"
                                                           :status "authorized")]))))

(deftest records-in-another-known-currency-are-set-aside-before-their-times-are-read
  (let [foreign (assoc paid :id "foreign" :currency "USD")]
    (is (= {:verdict :settled :charge-ids ["paid"]}
           (settlement/settlement-verdict order [paid (assoc foreign :at "yesterday") (dissoc foreign :at)])))))

(deftest a-relevant-charge-without-a-readable-time-is-named-and-nothing-is-guessed
  (is (= {:verdict :invalid-charge :ids ["paid" "late"]}
         (settlement/settlement-verdict order [(assoc paid :at "2026-12-26 15:01") paid
                                               (dissoc (assoc paid :id "late" :currency " ") :at)
                                               (assoc paid :id "far" :at "2027-03-01T00:00:00Z")
                                               (assoc paid :id "far" :at "2027-03-02T00:00:00Z" :amount "1.00")]))))

(deftest an-unknown-status-beside-another-status-of-the-same-charge-is-conflicting
  (is (= {:verdict :conflicting-records :ids ["paid"]}
         (settlement/settlement-verdict order [paid (assoc paid :status "posted")])))
  (is (= {:verdict :conflicting-records :ids ["paid"]}
         (settlement/settlement-verdict order [(assoc paid :status "odd") (assoc paid :status "posted")])))
  (is (= {:verdict :unknown-status :statuses ["posted"] :charge-ids ["paid"]}
         (settlement/settlement-verdict order [(assoc paid :status "posted") (assoc paid :status " Posted")]))))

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
  (let [paid {:id "paid" :status "settled" :amount "199.90" :at "2026-12-26T15:01:00Z" :currency "BRL"
              :title "EXAMPLE STORE*ORDER"}
        extra {:id "extra" :status "pending" :amount "35.00" :at "2026-12-28T10:00:00Z"
               :title "Example Store Marketplace"}]
    (is (= {:verdict :possible-double-charge :charge-ids ["paid"] :review-ids ["extra"]}
           (settlement/settlement-verdict order [paid extra])))
    (is (match? {:verdict :settled} (settlement/settlement-verdict order [paid (assoc extra :status "denied")])))
    (is (match? {:verdict :settled}
                (settlement/settlement-verdict order [paid (assoc extra :title "Other Shop")])))
    (is (match? {:verdict :settled} (settlement/settlement-verdict order [paid (dissoc extra :title)])))
    (is (= {:verdict :ambiguous :reason :missing-merchant :charge-ids ["paid"]}
           (settlement/settlement-verdict (dissoc order :merchant) [paid extra])))))

(def ^:private refund
  {:id "refund" :status "settled" :amount "-199.90" :at "2026-12-27T10:00:00Z" :currency "BRL" :title "Example Store"})

(deftest with-a-merchant-the-payment-and-the-refund-must-come-from-it
  (let [store-paid (assoc paid :title "EXAMPLE STORE*1")]
    (is (match? {:verdict :settled :charge-ids ["paid"]} (settlement/settlement-verdict order [store-paid])))
    (is (match? {:verdict :not-found-yet}
                (settlement/settlement-verdict order [(assoc paid :title "Other Shop")])))
    (is (match? {:verdict :not-found-yet} (settlement/settlement-verdict order [(dissoc paid :title)])))
    (is (match? {:verdict :refunded :credit-ids ["refund"]}
                (settlement/settlement-verdict order [store-paid refund])))
    (is (match? {:verdict :settled :credit-ids m/absent}
                (settlement/settlement-verdict order [store-paid (assoc refund :title "Other Shop")])))
    (is (match? {:verdict :settled :credit-ids m/absent}
                (settlement/settlement-verdict order [store-paid (dissoc refund :title)])))))

(deftest live-charges-from-one-merchant-that-add-up-to-the-total-need-review
  (let [half {:status "settled" :amount "99.95" :at "2026-12-26T15:01:00Z" :title "Example Store"}
        anonymous (dissoc order :merchant)]
    (is (= {:verdict :possible-double-charge :charge-ids [] :review-ids ["one" "two"]}
           (settlement/settlement-verdict anonymous [(assoc half :id "one")
                                                     (assoc half :id "two" :title "EXAMPLE STORE" :status "pending")])))
    (is (match? {:verdict :not-found-yet}
                (settlement/settlement-verdict anonymous [(assoc half :id "one")
                                                          (assoc half :id "two" :title "Other Shop")])))
    (is (match? {:verdict :not-found-yet}
                (settlement/settlement-verdict anonymous [(assoc half :id "one")
                                                          (assoc half :id "two" :amount "50.00")])))
    (is (match? {:verdict :not-found-yet}
                (settlement/settlement-verdict anonymous [(dissoc (assoc half :id "one") :title)
                                                          (dissoc (assoc half :id "two") :title)])))))

(deftest a-refund-later-in-the-month-is-still-reported
  (is (match? {:verdict :refunded :credit-ids ["refund"]}
              (settlement/settlement-verdict order [paid (assoc refund :at "2027-01-20T10:00:00Z")]))))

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

(deftest an-order-total-that-is-not-a-positive-amount-is-refused
  (doseq [total [nil "R$ 199,90" 0 "0.00" "-199.90" -5M ##NaN "1E-99999999" (apply str (repeat 70 "9"))]]
    (testing (pr-str total)
      (doseq [charges [[] [paid] [refund]]]
        (is (= {:reason :invalid-amount :field :total}
               (try (settlement/settlement-verdict (assoc order :total total) charges)
                    (catch clojure.lang.ExceptionInfo refusal (ex-data refusal)))))))))

(deftest a-refund-of-the-order-total-is-never-a-payment
  (is (= {:verdict :refunded :charge-ids [] :credit-ids ["refund"]}
         (settlement/settlement-verdict order [(assoc refund :at "2026-12-26T15:01:00Z")]))))

(deftest a-paid-order-that-was-refunded-is-reported-as-refunded
  (is (= {:verdict :refunded :charge-ids ["paid"] :credit-ids ["refund"]}
         (settlement/settlement-verdict order [paid refund]))))

(deftest a-credit-that-has-not-settled-is-a-refund-still-pending
  (doseq [credit-status ["pending" "authorized" "unsettled" " Pending "]]
    (testing credit-status
      (is (= {:verdict :refund-pending :charge-ids ["paid"] :credit-ids ["refund"]}
             (settlement/settlement-verdict order [paid (assoc refund :status credit-status)]))))))

(deftest a-settled-credit-beside-a-pending-one-means-refunded
  (is (= {:verdict :refunded :charge-ids ["paid"] :credit-ids ["pending" "settled"]}
         (settlement/settlement-verdict order [paid (assoc refund :id "pending" :status "pending")
                                               (assoc refund :id "settled" :at "2026-12-28T10:00:00Z")]))))

(deftest a-smaller-credit-is-not-a-refund-of-the-order
  (is (match? {:verdict :settled :credit-ids m/absent}
              (settlement/settlement-verdict order [(charge "settled" "199.90" "2026-12-26T15:01:00Z")
                                                    (charge "settled" "-50.00" "2026-12-26T15:05:00Z")]))))

(deftest a-charge-in-another-currency-is-not-the-order
  (let [payment (charge "settled" "199.90" "2026-12-26T15:01:00Z")]
    (is (match? {:verdict :not-found-yet} (settlement/settlement-verdict order [(assoc payment :currency "USD")])))
    (is (match? {:verdict :settled} (settlement/settlement-verdict order [payment])))))

(deftest without-a-currency-a-payment-or-refund-is-only-ambiguous
  (doseq [[case-name currency-order charges]
          [["order without currency" (dissoc order :currency) [paid]]
           ["order without currency, payment with a blank one" (dissoc order :currency) [(assoc paid :currency " ")]]
           ["payment without currency" order [(dissoc paid :currency)]]
           ["order without currency, payment in USD" (dissoc order :currency) [(assoc paid :currency "USD")]]]]
    (testing case-name
      (is (= {:verdict :ambiguous :reason :missing-currency :charge-ids ["paid"]}
             (settlement/settlement-verdict currency-order charges)))))
  (is (= {:verdict :ambiguous :reason :missing-currency :charge-ids ["paid"] :credit-ids ["refund"]}
         (settlement/settlement-verdict order [paid (dissoc refund :currency)]))))

(deftest a-charge-with-a-blank-or-unusable-currency-stays-a-candidate-and-is-only-ambiguous
  (doseq [currency [" " "" "reais" "BR" 42 "\u00DFl" "\u017Frl"]]
    (testing (pr-str currency)
      (is (= {:verdict :ambiguous :reason :missing-currency :charge-ids ["paid"]}
             (settlement/settlement-verdict order [(assoc paid :currency currency)])))
      (is (= {:verdict :ambiguous :reason :missing-currency :charge-ids [] :credit-ids ["refund"]}
             (settlement/settlement-verdict order [(assoc refund :currency currency)]))))))

(deftest bank-charge-currencies-are-read-without-surrounding-spaces-and-in-any-case
  (doseq [currency [" brl " "\u00A0BRL\u00A0" "\u2003Brl"]]
    (is (= {:verdict :settled :charge-ids ["paid"]}
           (settlement/settlement-verdict order [(assoc paid :currency currency)]))
        (pr-str currency)))
  (is (= {:verdict :not-found-yet} (settlement/settlement-verdict order [(assoc paid :currency " usd")]))))

(deftest an-order-currency-is-read-trimmed-and-in-capitals-and-refused-only-when-not-three-letters
  (is (= {:verdict :settled :charge-ids ["paid"]}
         (settlement/settlement-verdict (assoc order :currency " brl ") [(assoc paid :currency "BRL ")])))
  (doseq [currency ["BR" " " "" "reais" 42]]
    (testing (pr-str currency)
      (is (= {:reason :invalid-currency :field :currency}
             (try (settlement/settlement-verdict (assoc order :currency currency) [paid])
                  (catch clojure.lang.ExceptionInfo refusal (ex-data refusal))))))))

(deftest without-a-merchant-a-payment-or-refund-is-only-ambiguous
  (doseq [anonymous [(dissoc order :merchant) (assoc order :merchant "  ") (assoc order :merchant 42)]]
    (testing (pr-str (:merchant anonymous))
      (is (= {:verdict :ambiguous :reason :missing-merchant :charge-ids ["paid"]}
             (settlement/settlement-verdict anonymous [paid])))
      (is (= {:verdict :ambiguous :reason :missing-merchant :charge-ids [] :credit-ids ["refund"]}
             (settlement/settlement-verdict anonymous [refund]))))))

(deftest a-merchant-that-normalizes-to-under-three-characters-or-no-letter-is-missing
  (doseq [merchant ["\u0301" "*2" " 2/3" "St" "St*3" "12345" "---"]]
    (testing (pr-str merchant)
      (is (= {:verdict :ambiguous :reason :missing-merchant :charge-ids ["paid"]}
             (settlement/settlement-verdict (assoc order :merchant merchant) [paid])))))
  (doseq [[merchant title] [["Sto" "EXAMPLE STORE"] ["12a" "SHOP 12A"]]]
    (testing merchant
      (is (= {:verdict :settled :charge-ids ["paid"]}
             (settlement/settlement-verdict (assoc order :merchant merchant) [(assoc paid :title title)]))))))

(deftest verdicts-that-claim-no-payment-or-refund-need-no-currency-or-merchant
  (let [bare (dissoc order :currency :merchant)]
    (is (match? {:verdict :authorized-not-posted}
                (settlement/settlement-verdict bare [(assoc paid :status "pending")])))
    (is (match? {:verdict :refund-pending} (settlement/settlement-verdict bare [(assoc refund :status "pending")])))
    (is (match? {:verdict :denied} (settlement/settlement-verdict bare [(assoc paid :status "denied")])))))

(deftest charge-currencies-and-statuses-are-compared-in-any-case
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

(deftest a-charge-first-seen-before-the-window-is-another-purchase-whatever-its-status
  (let [earlier {:id "earlier" :status "posted" :amount "35.00" :at "2026-12-26T13:00:00Z" :currency "BRL"}]
    (is (= {:verdict :settled :charge-ids ["paid"]}
           (settlement/settlement-verdict order [paid earlier (assoc earlier :at "2026-12-26T16:00:00Z")])))))

(deftest merchant-names-match-without-accents-spacing-or-instalment-marks
  (let [store-order (assoc order :merchant "Exemplo  Lojã")]
    (doseq [title ["EXEMPLO LOJA*2" "Exemplo   Loja 2/3" "exemplo loja parcela 2" "EXEMPLO LOJÁ"]]
      (testing title
        (is (= {:verdict :possible-double-charge :charge-ids ["paid"] :review-ids ["extra"]}
               (settlement/settlement-verdict store-order [paid {:id "extra" :status "pending" :amount "35.00"
                                                                 :at "2026-12-28T10:00:00Z" :title title}])))))))

(deftest invisible-zero-width-characters-never-change-a-title
  (doseq [mark ["\u200B" "\u200C" "\u200D" "\u2060" "\uFEFF"]]
    (testing (format "U+%04X" (int (first mark)))
      (is (= {:verdict :settled :charge-ids ["paid"]}
             (settlement/settlement-verdict (assoc order :merchant (str "Example" mark " Store"))
                                            [(assoc paid :title (str "EXAMPLE" mark " STORE"))
                                             (assoc paid :title (str mark "EXAMPLE STORE" mark))])))
      (is (= {:verdict :not-found-yet}
             (settlement/settlement-verdict order [(assoc paid :title (str "EXAMPLE" mark "STORE"))]))))))

(defn- part
  "A live charge of one instalment of the order, with the given id, amount and statement title."
  [id amount title]
  {:id id :status "settled" :amount amount :at "2026-12-26T15:01:00Z" :title title})

(deftest instalments-with-numbered-titles-that-add-up-to-the-total-need-review
  (is (= {:verdict :possible-double-charge :charge-ids [] :review-ids ["1" "2" "3"]}
         (settlement/settlement-verdict order [(part "1" "66.63" "Example Store 1/3")
                                               (part "2" "66.63" "EXAMPLE  STORE 2/3")
                                               (part "3" "66.64" "Example Store parcela 3")]))))

(deftest instalments-written-as-n-de-m-or-in-brackets-or-parc-are-one-series
  (doseq [titles [["Example Store 1 de 3" "EXAMPLE STORE 2 DE 3" "Example Store 3 de 3"]
                  ["Example Store (1/3)" "EXAMPLE STORE ( 2 / 3 )" "Example Store (3/3)"]
                  ["EXAMPLE STORE PARC 01/03" "Example Store parc. 2/3" "EXAMPLE STORE PARC 3 DE 3"]
                  ["Example Store 1/3" "EXAMPLE STORE (2/3)" "Example Store 3 de 3"]]]
    (testing (first titles)
      (is (= {:verdict :possible-double-charge :charge-ids [] :review-ids ["1" "2" "3"]}
             (settlement/settlement-verdict (dissoc order :merchant)
                                            (mapv part ["1" "2" "3"] ["66.63" "66.63" "66.64"] titles)))))))

(deftest some-charges-of-one-merchant-that-add-up-to-the-total-need-review
  (is (= {:verdict :possible-double-charge :charge-ids [] :review-ids ["a" "c"]}
         (settlement/settlement-verdict (dissoc order :merchant)
                                        [(part "a" "99.95" "Example Store") (part "b" "12.00" "Example Store")
                                         (part "c" "99.95" "Example Store")]))))

(deftest a-split-counts-up-to-six-charges
  (is (match? {:verdict :possible-double-charge :review-ids ["1" "2" "3" "4" "5" "6"]}
              (settlement/settlement-verdict order (conj (mapv #(part (str %) "33.30" "Shop") (range 1 6))
                                                         (part "6" "33.40" "Shop")))))
  (is (match? {:verdict :not-found-yet}
              (settlement/settlement-verdict order (conj (mapv #(part (str %) "28.50" "Shop") (range 1 7))
                                                         (part "7" "28.90" "Shop"))))))

(deftest a-split-never-adds-up-charges-in-two-known-currencies
  (let [half {:status "settled" :amount "99.95" :at "2026-12-26T15:01:00Z" :title "Example Store"}
        unsure (dissoc order :merchant :currency)]
    (is (match? {:verdict :not-found-yet}
                (settlement/settlement-verdict unsure [(assoc half :id "one" :currency "BRL")
                                                       (assoc half :id "two" :currency "USD")])))
    (doseq [other-currency ["brl " nil " "]]
      (testing (pr-str other-currency)
        (is (= {:verdict :possible-double-charge :charge-ids [] :review-ids ["one" "two"]}
               (settlement/settlement-verdict unsure [(assoc half :id "one" :currency "BRL")
                                                      (assoc half :id "two" :currency other-currency)])))))
    (is (= {:verdict :possible-double-charge :charge-ids [] :review-ids ["one" "three"]}
           (settlement/settlement-verdict unsure [(assoc half :id "one" :currency "BRL")
                                                  (assoc half :id "two" :currency "USD" :amount "10.00")
                                                  (assoc half :id "three")])))))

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

(deftest an-amount-text-of-sixty-four-characters-is-still-read
  (let [padded (str (apply str (repeat 58 "0")) "199.90")]
    (is (= 64 (count padded)))
    (is (= {:verdict :settled :charge-ids ["paid"]}
           (settlement/settlement-verdict order [(assoc paid :amount padded)])))))
