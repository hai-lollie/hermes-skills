(ns shopping-protocol.logic.ledger-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.matchers :as m]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.logic.ledger :as ledger]))

(def ^:private zone "America/Sao_Paulo")

(def ^:private card {:ending "0000" :max-spend-month 1000 :max-spend-currency "BRL"})

(def ^:private entries
  [{:at "2026-12-02T10:00:00-03:00" :card-ending "0000" :amount 300M :currency "BRL" :site "shop.example"}
   {:at "2026-12-31T23:30:00-03:00" :card-ending "0000" :amount 200M :currency "BRL" :site "shop.example"}
   {:at "2027-01-01T03:30:00Z" :card-ending "0000" :amount 999M :currency "BRL" :site "shop.example"}
   {:at "2026-11-30T23:00:00-03:00" :card-ending "0000" :amount 999M :currency "BRL" :site "shop.example"}
   {:at "2026-12-10T10:00:00-03:00" :card-ending "1111" :amount 999M :currency "BRL" :site "shop.example"}
   {:at "2026-12-11T10:00:00-03:00" :card-ending "0000" :amount 40M :currency "USD" :site "shop.example"}])

(def ^:private hours 24)

(defn- cap-verdict
  "The monthly cap verdict with budget reservations lasting a day."
  [cap-card lines order now zone]
  (ledger/monthly-cap-verdict cap-card lines order now zone hours))

(def ^:private now "2026-12-26T12:00:00-03:00")

(defn- reservation-line
  "A stored reservation of card 0000 in BRL on shop.example."
  [purchase-id amount at]
  {:kind :reservation :purchase-id purchase-id :at at :card-ending "0000" :amount amount :currency "BRL"
   :site "shop.example"})

(deftest the-month-counts-only-this-card-currency-and-local-month
  (is (== 500 (ledger/month-spent entries "0000" "BRL" "2026-12-26T12:00:00-03:00" zone))))

(deftest a-purchase-that-fits-the-monthly-cap-may-go-ahead
  (is (match? {:verdict :within-cap :spent 500M :remaining-after 0M}
              (cap-verdict card entries {:amount 500 :currency "BRL"}
                           "2026-12-26T12:00:00-03:00" zone))))

(deftest a-purchase-over-the-monthly-cap-stops
  (is (match? {:verdict :over-cap :over-by 0.01M}
              (cap-verdict card entries {:amount 500.01M :currency "BRL"}
                           "2026-12-26T12:00:00-03:00" zone))))

(deftest a-card-without-a-cap-has-no-monthly-limit-but-reports-its-spending
  (is (match? {:verdict :no-cap :spent 500.00M :reserved 0.00M}
              (cap-verdict (dissoc card :max-spend-month) entries {:amount 5000 :currency "BRL"}
                           "2026-12-26T12:00:00-03:00" zone))))

(deftest a-purchase-in-another-currency-than-the-cap-cannot-be-checked-but-reports-its-spending
  (is (match? {:verdict :currency-mismatch :cap-currency "BRL" :purchase-currency "USD" :spent 40.00M
               :reserved 10.00M}
              (cap-verdict card (conj entries (assoc (reservation-line "order-9" 10.00M now) :currency "USD"))
                           {:amount 10 :currency "USD"} now zone))))

(deftest a-purchase-currency-is-read-trimmed-and-in-capitals-and-refused-only-when-not-three-letters
  (doseq [currency [" brl" "BRL "]]
    (testing (pr-str currency)
      (is (= (cap-verdict card entries {:amount 10 :currency "BRL"} now zone)
             (cap-verdict card entries {:amount 10 :currency currency} now zone)))
      (is (match? {:entries [{:currency "BRL"}]}
                  (ledger/reserve card [] {:purchase-id "order-1" :amount 10 :currency currency :site "shop.example"
                                           :at now}
                                  zone hours)))))
  (doseq [currency ["BR" "BRLL" " " "" nil]]
    (testing (pr-str currency)
      (is (= {:reason :invalid-currency :field :currency}
             (try (cap-verdict card entries {:amount 10 :currency currency} now zone)
                  (catch clojure.lang.ExceptionInfo refusal (ex-data refusal)))))
      (is (= {:reason :invalid-currency :field :currency}
             (try (ledger/reserve card [] {:purchase-id "order-1" :amount 10 :currency currency :site "shop.example"
                                           :at now}
                                  zone hours)
                  (catch clojure.lang.ExceptionInfo refusal (ex-data refusal))))))))

(deftest a-purchase-amount-must-be-a-positive-number
  (doseq [[cap-card amount] [[card 0] [card -5] [card "10"] [card nil] [(dissoc card :max-spend-month) -5]
                             [card ##Inf] [card ##NaN] [card 1/3]]]
    (testing (pr-str amount)
      (is (match? {:reason :invalid-amount :field :amount}
                  (try (cap-verdict cap-card entries {:amount amount :currency "BRL"}
                                    "2026-12-26T12:00:00-03:00" zone)
                       (catch clojure.lang.ExceptionInfo refusal (ex-data refusal))))))))

(deftest a-recorded-purchase-keeps-only-what-the-cap-needs
  (is (= {:kind :purchase :purchase-id "order-1" :at "2026-12-26T12:00:00-03:00" :card-ending "0000" :amount 199.90M
          :currency "BRL" :site "shop.example"}
         (ledger/purchase-entry {:purchase-id "order-1" :at "2026-12-26T12:00:00-03:00" :card-ending "0000"
                                 :amount 199.9 :currency "BRL" :site "shop.example" :item "private item name"}))))

(deftest an-incomplete-purchase-is-not-recorded
  (let [complete {:purchase-id "order-1" :card-ending "0000" :amount 1 :currency "BRL" :at "2026-12-26T12:00:00Z"
                  :site "s.example"}]
    (doseq [[field value] [[:card-ending "000"] [:amount -1] [:currency "BR"] [:at "today"] [:site ""] [:site 42]
                           [:amount ##Inf] [:amount 1/3] [:purchase-id nil] [:purchase-id ""] [:purchase-id "  "]
                           [:purchase-id 42] [:purchase-id (apply str (repeat 129 "x"))]]]
      (is (thrown? clojure.lang.ExceptionInfo (ledger/purchase-entry (assoc complete field value)))
          (pr-str field value)))
    (is (match? {:purchase-id (apply str (repeat 128 "x"))}
                (ledger/purchase-entry (assoc complete :purchase-id (apply str (repeat 128 "x"))))))))

(deftest an-amount-that-is-not-whole-cents-is-refused-before-recording
  (doseq [amount [0.001M 0.004 199.905M 0.0000001M 1E-99999999M]]
    (testing (pr-str amount)
      (is (match? {:reason :invalid-amount :field :amount}
                  (try (ledger/purchase-entry {:purchase-id "order-1" :at "2026-12-26T12:00:00-03:00"
                                               :card-ending "0000" :amount amount :currency "BRL" :site "shop.example"})
                       (catch clojure.lang.ExceptionInfo refusal (ex-data refusal))))))))

(deftest trailing-zeros-do-not-make-an-amount-finer-than-cents
  (is (match? {:amount 199.90M}
              (ledger/purchase-entry {:purchase-id "order-1" :at "2026-12-26T12:00:00-03:00" :card-ending "0000"
                                      :amount 199.900000M :currency "BRL" :site "shop.example"}))))

(def ^:private legacy-line
  {:at "2026-12-02T10:00:00-03:00" :card-ending "0000" :amount 300.00M :currency "BRL" :site "shop.example"})

(deftest a-stored-line-without-a-kind-is-a-purchase-from-before-purchase-ids
  (is (= legacy-line (ledger/entry (assoc legacy-line :item "private item name")))))

(deftest a-stored-line-with-a-kind-keeps-its-kind-and-purchase-id
  (is (= (assoc legacy-line :kind :purchase :purchase-id "order-1")
         (ledger/entry (assoc legacy-line :kind :purchase :purchase-id "order-1")))))

(deftest a-stored-line-with-an-unknown-kind-or-a-half-of-the-pair-is-refused
  (doseq [line [(assoc legacy-line :kind :purchase) (assoc legacy-line :purchase-id "order-1")
                (assoc legacy-line :kind :gift :purchase-id "order-1")
                (assoc legacy-line :kind "purchase" :purchase-id "o")
                (assoc legacy-line :kind nil) (assoc legacy-line :kind :purchase :purchase-id "")
                (assoc legacy-line :kind :purchase :purchase-id "order-1" :amount -1)]]
    (is (thrown? clojure.lang.ExceptionInfo (ledger/entry line)) (pr-str line))))

(def ^:private purchase
  {:purchase-id "order-1" :card-ending "0000" :amount 199.90M :currency "BRL" :site "shop.example"
   :at "2026-12-26T12:00:00-03:00"})

(deftest recording-a-new-purchase-appends-it
  (is (= {:outcome {:recorded? true :entries 2} :entries [legacy-line (ledger/purchase-entry purchase)]}
         (ledger/record-purchase [legacy-line] purchase))))

(deftest an-identical-retry-is-already-recorded-and-writes-nothing
  (let [recorded (ledger/purchase-entry (assoc purchase :at "2026-12-26T11:00:00-03:00"))]
    (is (= {:outcome {:recorded? true :already-recorded? true}}
           (ledger/record-purchase [legacy-line recorded] (assoc purchase :amount 199.9))))))

(deftest the-same-purchase-id-with-other-details-is-a-conflict
  (let [recorded (ledger/purchase-entry purchase)]
    (doseq [[field value] [[:card-ending "1111"] [:amount 10M] [:currency "USD"] [:site "other.example"]]]
      (is (= {:outcome {:error :purchase-id-conflict}}
             (ledger/record-purchase [recorded] (assoc purchase field value)))
          (pr-str field)))))

(deftest a-purchase-without-a-usable-id-is-refused-before-the-ledger-changes
  (is (match? {:reason :invalid-purchase-id :field :purchase-id}
              (try (ledger/record-purchase [] (dissoc purchase :purchase-id))
                   (catch clojure.lang.ExceptionInfo refusal (ex-data refusal))))))

(deftest a-cap-check-refuses-an-amount-that-is-not-whole-cents
  (is (match? {:reason :invalid-amount :field :amount}
              (try (cap-verdict card entries {:amount 0.001M :currency "BRL"}
                                "2026-12-26T12:00:00-03:00" zone)
                   (catch clojure.lang.ExceptionInfo refusal (ex-data refusal))))))

(deftest live-reservations-count-against-the-cap-and-are-reported-apart
  (let [held (conj entries (reservation-line "order-9" 100.00M "2026-12-26T11:00:00-03:00"))]
    (is (match? {:verdict :within-cap :spent 500.00M :reserved 100.00M :remaining-after 0.00M :stale-reservations []}
                (cap-verdict card held {:amount 400 :currency "BRL"} now zone)))
    (is (match? {:verdict :over-cap :spent 500.00M :reserved 100.00M :over-by 0.01M}
                (cap-verdict card held {:amount 400.01M :currency "BRL"} now zone)))))

(deftest a-reservation-made-last-month-still-holds-budget-while-it-is-live
  (is (match? {:verdict :within-cap :spent 0.00M :reserved 100.00M :remaining-after 800.00M}
              (cap-verdict card [(reservation-line "order-9" 100.00M "2026-11-30T23:00:00-03:00")]
                           {:amount 100 :currency "BRL"} "2026-12-01T01:00:00-03:00" zone))))

(deftest reservations-of-another-card-or-currency-do-not-count
  (is (match? {:verdict :within-cap :reserved 0.00M}
              (cap-verdict card [(assoc (reservation-line "order-9" 100.00M now) :card-ending "1111")
                                 (assoc (reservation-line "order-8" 100.00M now) :currency "USD")]
                           {:amount 100 :currency "BRL"} now zone))))

(deftest a-reservation-older-than-the-reservation-hours-stops-counting-and-is-reported-stale
  (let [lines [(reservation-line "old" 100.00M "2026-12-25T11:59:59-03:00")
               (reservation-line "edge" 50.00M "2026-12-25T12:00:00-03:00")]]
    (is (match? {:verdict :within-cap :reserved 50.00M :stale-reservations ["old"]}
                (cap-verdict card lines {:amount 100 :currency "BRL"} now zone)))
    (is (match? {:verdict :no-cap :stale-reservations ["old"]}
                (cap-verdict (dissoc card :max-spend-month) lines {:amount 100 :currency "BRL"} now zone)))))

(def ^:private order-2
  {:purchase-id "order-2" :card-ending "0000" :amount 400M :currency "BRL" :site "shop.example" :at now})

(deftest a-reservation-that-fits-the-cap-is-added-to-the-ledger
  (is (match? {:outcome {:verdict :reserved :purchase-id "order-2" :spent 500.00M :reserved 0.00M
                         :remaining-after 100.00M :expires-at "2026-12-27T12:00:00-03:00"
                         :renewed? m/absent :already-reserved? m/absent}
               :entries (conj entries (reservation-line "order-2" 400.00M now))}
              (ledger/reserve card entries order-2 zone hours))))

(deftest a-reservation-takes-the-chosen-card-ending
  (is (match? {:entries [(reservation-line "order-2" 400.00M now)]}
              (ledger/reserve card [] (dissoc order-2 :card-ending) zone hours))))

(deftest a-reservation-over-the-cap-writes-nothing
  (is (= {:outcome {:verdict :over-cap :spent 500.00M :reserved 0.00M :cap 1000.00M :over-by 0.01M
                    :stale-reservations []}}
         (ledger/reserve card entries (assoc order-2 :amount 500.01M) zone hours))))

(deftest a-reservation-in-another-currency-than-the-cap-writes-nothing
  (is (match? {:outcome {:verdict :currency-mismatch} :entries m/absent}
              (ledger/reserve card entries (assoc order-2 :currency "USD") zone hours))))

(deftest a-card-without-a-cap-reserves-any-amount
  (is (match? {:outcome {:verdict :reserved :purchase-id "order-2"}
               :entries [(reservation-line "order-2" 9999.00M now)]}
              (ledger/reserve (dissoc card :max-spend-month) [] (assoc order-2 :amount 9999) zone hours))))

(deftest a-repeated-live-reservation-is-renewed-now-and-a-reused-id-is-a-conflict
  (let [held [(reservation-line "order-2" 400.00M "2026-12-26T11:00:00-03:00")]]
    (is (= {:outcome {:verdict :reserved :purchase-id "order-2" :already-reserved? true :spent 0.00M :reserved 0.00M
                      :cap 1000.00M :remaining-after 600.00M :stale-reservations []
                      :expires-at "2026-12-27T12:00:00-03:00"}
            :entries [(reservation-line "order-2" 400.00M now)]}
           (ledger/reserve card held order-2 zone hours)))
    (is (= {:outcome {:error :purchase-id-conflict}}
           (ledger/reserve card held (assoc order-2 :amount 300) zone hours)))
    (is (= {:outcome {:error :purchase-id-conflict}}
           (ledger/reserve card [(ledger/purchase-entry order-2)] order-2 zone hours)))))

(deftest a-repeated-live-reservation-is-renewed-without-counting-itself-twice
  (is (match? {:outcome {:verdict :reserved :purchase-id "order-2" :already-reserved? true :remaining-after 100.00M}
               :entries (conj entries (reservation-line "order-2" 400.00M now))}
              (ledger/reserve card (conj entries (reservation-line "order-2" 400.00M "2026-12-26T11:00:00-03:00"))
                              order-2 zone hours))))

(deftest a-repeated-live-reservation-the-cap-no-longer-admits-is-kept-and-reported
  (let [held (conj entries (reservation-line "order-2" 400.00M "2026-12-26T11:00:00-03:00"))]
    (is (= {:outcome {:verdict :over-cap :reservation-kept? true :spent 500.00M :reserved 0.00M :cap 800.00M
                      :over-by 100.00M :stale-reservations [] :expires-at "2026-12-27T11:00:00-03:00"}}
           (ledger/reserve (assoc card :max-spend-month 800) held order-2 zone hours)))
    (is (match? {:outcome {:verdict :currency-mismatch :reservation-kept? true} :entries m/absent}
                (ledger/reserve (assoc card :max-spend-currency "USD") held order-2 zone hours)))))

(def ^:private stale-at "2026-12-25T11:59:59-03:00")

(deftest a-repeated-reservation-whose-hold-went-stale-is-renewed-now-when-it-still-fits
  (is (= {:outcome {:verdict :reserved :purchase-id "order-2" :renewed? true :spent 500.00M :reserved 0.00M
                    :cap 1000.00M :remaining-after 100.00M :stale-reservations []
                    :expires-at "2026-12-27T12:00:00-03:00"}
          :entries (conj entries (reservation-line "order-2" 400.00M now))}
         (ledger/reserve card (into [(reservation-line "order-2" 400.00M stale-at)] entries) order-2 zone hours))))

(deftest a-repeated-reservation-whose-stale-hold-no-longer-fits-writes-nothing
  (is (= {:outcome {:verdict :over-cap :spent 500.00M :reserved 0.00M :cap 1000.00M :over-by 0.01M
                    :stale-reservations [] :expires-at "2026-12-26T11:59:59-03:00"}}
         (ledger/reserve card (conj entries (reservation-line "order-2" 500.01M stale-at))
                         (assoc order-2 :amount 500.01M) zone hours))))

(deftest a-stale-reservation-with-other-details-is-still-a-conflict
  (is (= {:outcome {:error :purchase-id-conflict}}
         (ledger/reserve card [(reservation-line "order-2" 400.00M stale-at)] (assoc order-2 :amount 300) zone hours))))

(deftest a-reservation-needs-a-usable-purchase-id
  (is (match? {:reason :invalid-purchase-id :field :purchase-id}
              (try (ledger/reserve card [] (assoc order-2 :purchase-id " ") zone hours)
                   (catch clojure.lang.ExceptionInfo refusal (ex-data refusal))))))

(deftest a-stored-ledger-where-two-lines-share-a-purchase-id-is-refused-whole
  (let [reserved (reservation-line "order-2" 400.00M now)]
    (doseq [lines [[reserved (ledger/purchase-entry order-2)] [legacy-line reserved legacy-line reserved]]]
      (testing (count lines)
        (is (match? {:reason :duplicate-purchase-id}
                    (try (ledger/stored-entries lines)
                         (catch clojure.lang.ExceptionInfo refusal (ex-data refusal)))))))
    (is (= [legacy-line legacy-line reserved (ledger/purchase-entry purchase)]
           (ledger/stored-entries [legacy-line legacy-line reserved
                                   (assoc (ledger/purchase-entry purchase) :item "x")])))))

(deftest recording-a-reserved-purchase-turns-the-reservation-into-the-purchase
  (let [held [legacy-line (reservation-line "order-2" 400.00M "2026-12-26T11:00:00-03:00")]]
    (is (= {:outcome {:recorded? true :entries 2} :entries [legacy-line (ledger/purchase-entry order-2)]}
           (ledger/record-purchase held order-2)))
    (is (= {:outcome {:error :purchase-id-conflict}}
           (ledger/record-purchase held (assoc order-2 :amount 401))))))

(deftest a-placed-order-is-recorded-even-when-its-hold-went-stale-or-never-existed
  (doseq [held [[legacy-line (reservation-line "order-2" 400.00M stale-at)] [legacy-line]]]
    (testing (count held)
      (is (= {:outcome {:recorded? true :entries 2} :entries [legacy-line (ledger/purchase-entry order-2)]}
             (ledger/record-purchase held order-2))))))

(deftest releasing-a-reservation-drops-only-that-reservation
  (let [held [legacy-line (reservation-line "order-2" 400.00M now) (reservation-line "order-3" 10.00M now)]]
    (is (= {:outcome {:released? true :purchase-id "order-2"}
            :entries [legacy-line (reservation-line "order-3" 10.00M now)]}
           (ledger/release held "order-2")))))

(deftest a-recorded-purchase-or-an-unknown-id-is-not-released
  (is (= {:outcome {:released? false :reason :already-recorded}}
         (ledger/release [(ledger/purchase-entry order-2)] "order-2")))
  (is (= {:outcome {:released? false :reason :not-reserved}}
         (ledger/release [legacy-line] "order-2")))
  (is (match? {:reason :invalid-purchase-id}
              (try (ledger/release [] "") (catch clojure.lang.ExceptionInfo refusal (ex-data refusal))))))
