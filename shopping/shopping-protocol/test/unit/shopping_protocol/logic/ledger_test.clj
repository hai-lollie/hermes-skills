(ns shopping-protocol.logic.ledger-test
  (:require [clojure.test :refer [deftest is testing]]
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

(deftest the-month-counts-only-this-card-currency-and-local-month
  (is (== 500 (ledger/month-spent entries "0000" "BRL" "2026-12-26T12:00:00-03:00" zone))))

(deftest a-purchase-that-fits-the-monthly-cap-may-go-ahead
  (is (match? {:verdict :within-cap :spent 500M :remaining-after 0M}
              (ledger/monthly-cap-verdict card entries {:amount 500 :currency "BRL"}
                                          "2026-12-26T12:00:00-03:00" zone))))

(deftest a-purchase-over-the-monthly-cap-stops
  (is (match? {:verdict :over-cap :over-by 0.01M}
              (ledger/monthly-cap-verdict card entries {:amount 500.01M :currency "BRL"}
                                          "2026-12-26T12:00:00-03:00" zone))))

(deftest a-card-without-a-cap-has-no-monthly-limit
  (is (match? {:verdict :no-cap}
              (ledger/monthly-cap-verdict (dissoc card :max-spend-month) entries {:amount 5000 :currency "BRL"}
                                          "2026-12-26T12:00:00-03:00" zone))))

(deftest a-purchase-in-another-currency-than-the-cap-cannot-be-checked
  (is (match? {:verdict :currency-mismatch :cap-currency "BRL" :purchase-currency "USD"}
              (ledger/monthly-cap-verdict card entries {:amount 10 :currency "USD"} "2026-12-26T12:00:00-03:00" zone))))

(deftest a-purchase-amount-must-be-a-positive-number
  (doseq [[cap-card amount] [[card 0] [card -5] [card "10"] [card nil] [(dissoc card :max-spend-month) -5]
                             [card ##Inf] [card ##NaN] [card 1/3]]]
    (testing (pr-str amount)
      (is (match? {:reason :invalid-amount :field :amount}
                  (try (ledger/monthly-cap-verdict cap-card entries {:amount amount :currency "BRL"}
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
    (doseq [[field value] [[:card-ending "000"] [:amount -1] [:currency "brl"] [:at "today"] [:site ""] [:site 42]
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
              (try (ledger/monthly-cap-verdict card entries {:amount 0.001M :currency "BRL"}
                                               "2026-12-26T12:00:00-03:00" zone)
                   (catch clojure.lang.ExceptionInfo refusal (ex-data refusal))))))
