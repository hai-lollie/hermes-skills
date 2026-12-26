(ns shopping-protocol.logic.price-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.logic.price :as price]))

(def ^:private offer
  {:card-price 120.00M :pix-price 108.00M :quantity 2 :shipping 15.50M :import-taxes 0M :units-per-pack 10
   :currency "BRL"})

(deftest card-and-pix-totals-are-stated-separately
  (is (match? {:card {:total 255.50M :unit-cost 12.78M}
               :pix {:total 231.50M :unit-cost 11.58M}
               :pix-saving 24.00M}
              (price/order-totals offer))))

(deftest an-offer-without-a-pix-price-has-only-the-card-total
  (is (match? {:card {:total 255.50M} :pix nil :pix-saving nil}
              (price/order-totals (dissoc offer :pix-price)))))

(deftest missing-quantity-shipping-and-taxes-count-as-one-item-with-no-extras
  (is (match? {:card {:total 99.90M :unit-cost 99.90M}}
              (price/order-totals {:card-price 99.9}))))

(deftest a-unit-cost-that-does-not-divide-evenly-is-rounded-to-cents
  (is (match? {:card {:total 10.00M :unit-cost 3.33M}}
              (price/order-totals {:card-price 10 :units-per-pack 3}))))

(deftest a-total-within-the-maximum-may-go-ahead
  (is (match? {:verdict :within-max :card {:within-max? true} :pix {:within-max? true}}
              (price/budget-verdict (price/order-totals offer) {:max-total 300 :max-currency "BRL"}))))

(deftest the-maximum-counts-the-card-total-because-the-card-pays
  (is (match? {:verdict :over-max :over-by 5.50M :card {:within-max? false} :pix {:within-max? true}}
              (price/budget-verdict (price/order-totals offer) {:max-total 250 :max-currency "BRL"}))))

(deftest a-total-exactly-at-the-maximum-is-within-it
  (is (match? {:verdict :within-max}
              (price/budget-verdict (price/order-totals offer) {:max-total 255.50M :max-currency "BRL"}))))

(deftest without-a-maximum-the-user-confirms-the-prices-before-anything-past-the-cart
  (is (match? {:verdict :confirm-prices-with-user}
              (price/budget-verdict (price/order-totals offer) {}))))

(deftest the-totals-name-the-offer-currency
  (is (match? {:currency "BRL"} (price/order-totals offer))))

(deftest a-maximum-needs-its-currency
  (is (match? {:verdict :missing-currency :card {:total 255.50M}}
              (price/budget-verdict (price/order-totals offer) {:max-total 300}))))

(deftest an-offer-without-a-currency-cannot-be-held-against-a-maximum
  (is (match? {:verdict :missing-currency :card {:total 255.50M}}
              (price/budget-verdict (price/order-totals (dissoc offer :currency))
                                    {:max-total 300 :max-currency "BRL"}))))

(deftest a-maximum-in-another-currency-is-not-compared
  (is (match? {:verdict :currency-mismatch :currency "BRL" :max-currency "USD" :card {:total 255.50M}}
              (price/budget-verdict (price/order-totals offer) {:max-total 300 :max-currency "USD"}))))

(deftest prices-that-are-not-positive-amounts-are-refused
  (doseq [bad [{:card-price nil} {:card-price -1} {:card-price 0} {:card-price "12"}
               {:card-price 10 :quantity 0} {:card-price 10 :quantity 1.5} {:card-price 10 :shipping -2}]]
    (testing (pr-str bad)
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"price"
                            (price/order-totals bad))))))
