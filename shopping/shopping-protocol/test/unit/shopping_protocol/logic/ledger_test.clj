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
  (is (= {:at "2026-12-26T12:00:00-03:00" :card-ending "0000" :amount 199.90M :currency "BRL" :site "shop.example"}
         (ledger/purchase-entry {:at "2026-12-26T12:00:00-03:00" :card-ending "0000" :amount 199.9 :currency "BRL"
                                 :site "shop.example" :item "private item name"}))))

(deftest an-incomplete-purchase-is-not-recorded
  (doseq [bad [{:card-ending "000" :amount 1 :currency "BRL" :at "2026-12-26T12:00:00Z" :site "s.example"}
               {:card-ending "0000" :amount -1 :currency "BRL" :at "2026-12-26T12:00:00Z" :site "s.example"}
               {:card-ending "0000" :amount 1 :currency "brl" :at "2026-12-26T12:00:00Z" :site "s.example"}
               {:card-ending "0000" :amount 1 :currency "BRL" :at "today" :site "s.example"}
               {:card-ending "0000" :amount 1 :currency "BRL" :at "2026-12-26T12:00:00Z" :site ""}
               {:card-ending "0000" :amount 1 :currency "BRL" :at "2026-12-26T12:00:00Z" :site 42}
               {:card-ending "0000" :amount ##Inf :currency "BRL" :at "2026-12-26T12:00:00Z" :site "s.example"}
               {:card-ending "0000" :amount 1/3 :currency "BRL" :at "2026-12-26T12:00:00Z" :site "s.example"}]]
    (is (thrown? clojure.lang.ExceptionInfo (ledger/purchase-entry bad)) (pr-str bad))))

(deftest an-amount-that-is-not-whole-cents-is-refused-before-recording
  (doseq [amount [0.001M 0.004 199.905M 0.0000001M 1E-99999999M]]
    (testing (pr-str amount)
      (is (match? {:reason :invalid-amount :field :amount}
                  (try (ledger/purchase-entry {:at "2026-12-26T12:00:00-03:00" :card-ending "0000" :amount amount
                                               :currency "BRL" :site "shop.example"})
                       (catch clojure.lang.ExceptionInfo refusal (ex-data refusal))))))))

(deftest trailing-zeros-do-not-make-an-amount-finer-than-cents
  (is (match? {:amount 199.90M}
              (ledger/purchase-entry {:at "2026-12-26T12:00:00-03:00" :card-ending "0000" :amount 199.900000M
                                      :currency "BRL" :site "shop.example"}))))

(deftest a-cap-check-refuses-an-amount-that-is-not-whole-cents
  (is (match? {:reason :invalid-amount :field :amount}
              (try (ledger/monthly-cap-verdict card entries {:amount 0.001M :currency "BRL"}
                                               "2026-12-26T12:00:00-03:00" zone)
                   (catch clojure.lang.ExceptionInfo refusal (ex-data refusal))))))
