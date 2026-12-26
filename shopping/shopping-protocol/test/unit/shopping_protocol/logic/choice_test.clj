(ns shopping-protocol.logic.choice-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.logic.choice :as choice]))

(def ^:private card-a {:ending "0000" :max-spend-month 500 :max-spend-currency "BRL"})
(def ^:private card-b {:ending "1111" :max-spend-currency "USD"
                       :bank-mcp {:server "example-bank" :tools ["card_bills"]}})

(def ^:private home {:label "Home" :street "Rua Exemplo" :number "123" :city "Cidade Exemplo" :postcode "01234-567"})
(def ^:private office {:label "Office" :street "Example Avenue" :number "900" :city "Sample Town" :postcode "90000"})

(deftest the-only-configured-card-is-used
  (is (match? {:status :chosen :card card-a} (choice/card-choice [card-a] nil))))

(deftest with-several-cards-and-none-named-the-user-picks-one
  (is (match? {:status :ask-user :card-endings ["0000" "1111"]} (choice/card-choice [card-a card-b] nil))))

(deftest a-named-card-is-the-only-card-allowed
  (is (match? {:status :chosen :card card-b} (choice/card-choice [card-a card-b] "1111")))
  (is (match? {:status :not-configured :card-ending "2222"} (choice/card-choice [card-a card-b] "2222"))))

(deftest no-configured-card-stops-the-purchase
  (is (match? {:status :not-configured} (choice/card-choice [] nil))))

(deftest the-only-configured-address-is-used
  (is (match? {:status :chosen :address home} (choice/address-choice [home] nil))))

(deftest with-several-addresses-the-user-picks-one-unless-named
  (is (match? {:status :ask-user :address-labels ["Home" "Office"]} (choice/address-choice [home office] nil)))
  (is (match? {:status :chosen :address office} (choice/address-choice [home office] "office"))))

(deftest sign-in-uses-the-first-available-password-system-in-configured-order
  (is (match? {:status :chosen :password-system :hermes-vault}
              (choice/sign-in-route [:proton-pass :hermes-vault] #{:hermes-vault})))
  (is (match? {:status :chosen :password-system :proton-pass}
              (choice/sign-in-route [:proton-pass :hermes-vault] #{:hermes-vault :proton-pass}))))

(deftest without-an-available-password-system-the-user-decides
  (is (match? {:status :ask-user :configured [:proton-pass]}
              (choice/sign-in-route [:proton-pass] #{:hermes-vault}))))
