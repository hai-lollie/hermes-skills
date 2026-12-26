(ns shopping-protocol.logic.choice-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.logic.choice :as choice]))

(def ^:private card-a {:ending "0000" :max-spend-month 500 :max-spend-currency "BRL" :bank-use-mcp false})
(def ^:private card-b {:ending "1111" :max-spend-currency "USD" :bank-use-mcp true})

(def ^:private home {:label "Home" :matches "Rua Exemplo, 123 - Apto 4, Bairro Teste, Cidade Exemplo - SP, 01234-567"})
(def ^:private office {:label "Office" :matches "Example Avenue 900, Sample Town, CA 90000, United States"})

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

(deftest a-checkout-address-matches-the-configured-one-in-any-format
  (doseq [shown ["RUA EXEMPLO 123, apto 4 - Bairro Teste - Cidade Exemplo/SP - CEP 01234567"
                 "Rua Exemplo, nº 123, Apto 4\nBairro Teste\n01234-567 Cidade Exemplo SP"]]
    (testing shown
      (is (choice/same-address? home shown)))))

(deftest a-different-number-or-postcode-is-another-address
  (doseq [shown ["Rua Exemplo, 321 - Apto 4, Bairro Teste, Cidade Exemplo - SP, 01234-567"
                 "Rua Exemplo, 123 - Apto 4, Bairro Teste, Cidade Exemplo - SP, 01234-999"
                 "Rua Exemplo, 123 - Apto 44, Bairro Teste, Cidade Exemplo - SP, 01234-567"
                 "Avenida Outra, 123 - Apto 4, Bairro Longe, Cidade Exemplo - SP, 01234-567"
                 ""]]
    (testing shown
      (is (not (choice/same-address? home shown))))))

(def ^:private block-flat {:label "Flat" :matches "Rua Flores 12, Bloco C, Apto 34, Cidade Exemplo, 01234-567"})

(deftest swapped-house-and-flat-numbers-are-another-address
  (is (not (choice/same-address? home "Rua Exemplo, 4 - Apto 123, Bairro Teste, Cidade Exemplo - SP, 01234-567")))
  (is (not (choice/same-address? block-flat "Rua Flores 34, Bloco C, Apto 12, Cidade Exemplo, 01234-567"))))

(deftest another-block-letter-is-another-address
  (is (not (choice/same-address? block-flat "Rua Flores 12, Bloco B, Apto 34, Cidade Exemplo, 01234-567"))))

(deftest an-extra-line-with-other-numbers-is-another-address
  (is (not (choice/same-address? home (str (:matches home) "\nAvenida Outra 99, 76543-210")))))

(deftest a-reformatted-block-and-flat-address-is-the-same-address
  (is (choice/same-address? block-flat "RUA FLORES 12 - BLOCO C - APTO 34 - CIDADE EXEMPLO - CEP 01234567")))

(deftest sign-in-uses-the-first-available-password-system-in-configured-order
  (is (match? {:status :chosen :password-system :hermes-vault}
              (choice/sign-in-route [:proton-pass :hermes-vault] #{:hermes-vault})))
  (is (match? {:status :chosen :password-system :proton-pass}
              (choice/sign-in-route [:proton-pass :hermes-vault] #{:hermes-vault :proton-pass}))))

(deftest without-an-available-password-system-the-user-decides
  (is (match? {:status :ask-user :configured [:proton-pass]}
              (choice/sign-in-route [:proton-pass] #{:hermes-vault}))))
