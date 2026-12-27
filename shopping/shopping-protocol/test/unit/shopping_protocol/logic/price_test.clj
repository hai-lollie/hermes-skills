(ns shopping-protocol.logic.price-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.matchers :as m]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.logic.price :as price]))

(defn- refusal
  "The ex-data of the refusal a call throws, without the refused value; nil when it does not throw."
  [call]
  (try (call) nil
       (catch clojure.lang.ExceptionInfo refused (dissoc (ex-data refused) :value))))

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

(deftest shipping-and-import-taxes-both-add-to-the-total
  (is (match? {:card {:total 275.50M} :pix {:total 251.50M}}
              (price/order-totals (assoc offer :import-taxes 20.00M)))))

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
  (is (match? {:verdict :within-max :card {:within-max? true}}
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

(deftest a-currency-is-read-trimmed-and-in-capitals-and-refused-only-when-not-three-letters
  (doseq [currency [" BRL" "BRL " "brl" " Brl "]]
    (testing (pr-str currency)
      (is (match? {:verdict :within-max :currency "BRL"}
                  (price/budget-verdict (price/order-totals (assoc offer :currency currency))
                                        {:max-total 300 :max-currency currency})))))
  (doseq [currency ["BR" "BRLL" "" " " "R$" :BRL]]
    (testing (pr-str currency)
      (is (= {:reason :invalid-currency :field :currency}
             (refusal #(price/budget-verdict (price/order-totals (assoc offer :currency currency))
                                             {:max-total 300 :max-currency "BRL"}))))
      (is (= {:reason :invalid-currency :field :max-currency}
             (refusal #(price/budget-verdict (price/order-totals offer) {:max-total 300 :max-currency currency})))))))

(deftest prices-that-are-not-positive-amounts-are-refused
  (doseq [[field bad] [[:card-price {:card-price nil}] [:card-price {:card-price -1}] [:card-price {:card-price 0}]
                       [:card-price {:card-price "12"}] [:quantity {:card-price 10 :quantity 0}]
                       [:quantity {:card-price 10 :quantity 1.5}] [:shipping {:card-price 10 :shipping -2}]]]
    (testing (pr-str bad)
      (is (= {:reason :invalid-price :field field} (refusal #(price/order-totals bad)))))))

(deftest prices-that-are-not-finite-decimal-amounts-are-refused
  (doseq [[field bad] [[:card-price {:card-price ##NaN}] [:card-price {:card-price ##Inf}]
                       [:card-price {:card-price 1/3}] [:pix-price {:card-price 10 :pix-price ##Inf}]
                       [:shipping {:card-price 10 :shipping ##Inf}] [:import-taxes {:card-price 10 :import-taxes 1/2}]
                       [:import-taxes {:card-price 10 :import-taxes ##NaN}]]]
    (testing (pr-str bad)
      (is (= {:reason :invalid-price :field field} (refusal #(price/order-totals bad)))))))

(deftest a-maximum-that-is-not-a-finite-amount-is-refused
  (doseq [maximum ["300" ##NaN ##Inf 1/3]]
    (testing (pr-str maximum)
      (is (= {:reason :invalid-price :field :max-total}
             (refusal #(price/budget-verdict (price/order-totals offer) {:max-total maximum :max-currency "BRL"})))))))

(deftest prices-with-huge-exponents-or-too-many-digits-are-refused-at-once
  (let [started (System/nanoTime)]
    (doseq [[field bad] [[:card-price {:card-price 1E-99999999M}] [:shipping {:card-price 10 :shipping 1E-99999999M}]
                         [:pix-price {:card-price 10 :pix-price 0.0000001M}]]]
      (testing (pr-str bad)
        (is (= {:reason :invalid-price :field field} (refusal #(price/order-totals bad))))))
    (is (= {:reason :invalid-price :field :max-total}
           (refusal #(price/budget-verdict (price/order-totals offer) {:max-total 1E-99999999M :max-currency "BRL"}))))
    (is (> 2000 (quot (- (System/nanoTime) started) 1000000)))))

(deftest the-maximum-is-held-against-the-exact-total-not-the-rounded-one
  (is (match? {:verdict :over-max :over-by 0.01M :card {:total 300.00M :within-max? false}
               :pix {:total 300.00M :within-max? false}}
              (price/budget-verdict (price/order-totals {:card-price 300.004M :pix-price 300.001M :currency "BRL"})
                                    {:max-total 300 :max-currency "BRL"}))))

(deftest a-float-maximum-or-price-in-exponent-notation-is-read-by-its-plain-value
  (let [verdict (price/budget-verdict (price/order-totals {:card-price 1.0E8 :shipping 1.0E7 :currency "BRL"})
                                      {:max-total 1.1E8 :max-currency "BRL"})]
    (is (match? {:verdict :within-max :card {:total 110000000.00M}} verdict))
    (is (= "110000000" (str (:maximum verdict))))))

(deftest a-shown-verdict-carries-only-rounded-totals
  (is (match? {:card (m/equals {:total 255.50M :unit-cost 12.78M :within-max? true})
               :pix (m/equals {:total 231.50M :unit-cost 11.58M :within-max? true})}
              (price/budget-verdict (price/order-totals offer) {:max-total 300 :max-currency "BRL"})))
  (is (match? {:card (m/equals {:total 255.50M :unit-cost 12.78M})
               :pix (m/equals {:total 231.50M :unit-cost 11.58M})}
              (price/budget-verdict (price/order-totals offer) {}))))
