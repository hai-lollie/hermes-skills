(ns shopping-protocol.logic.choice-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.logic.choice :as choice]))

(def ^:private card-a {:ending "0000" :max-spend-month 500 :max-spend-currency "BRL"})
(def ^:private card-b {:ending "1111" :max-spend-currency "USD"
                       :bank-mcp {:server "example-bank" :tools ["card_bills"]}})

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
                 "Rua Exemplo, nº 123, Apto 4\nBairro Teste\nCidade Exemplo SP\n01234 567"]]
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

(def ^:private five-digit-house {:label "Office" :matches "Example Avenue 12345, Town CA 90210"})

(deftest a-long-house-number-swapped-with-the-postcode-is-another-address
  (is (not (choice/same-address? five-digit-house "Example Avenue 90210, Town CA 12345")))
  (is (choice/same-address? five-digit-house "EXAMPLE AVENUE 12345 - TOWN, CA 90210")))

(deftest a-postcode-after-another-word-than-configured-is-another-address
  (is (not (choice/same-address? home "Rua Exemplo, 123 - Apto 4, Bairro Teste 01234-567, Cidade Exemplo - SP"))))

(deftest another-block-letter-is-another-address
  (is (not (choice/same-address? block-flat "Rua Flores 12, Bloco B, Apto 34, Cidade Exemplo, 01234-567"))))

(def ^:private block-tower {:label "Flat"
                            :matches "Rua Flores 12, Bloco C, Torre D, Apto 34, Cidade Exemplo, 01234-567"})

(deftest swapped-building-letters-are-another-address
  (is (not (choice/same-address? block-tower "Rua Flores 12, Bloco D, Torre C, Apto 34, Cidade Exemplo, 01234-567")))
  (is (choice/same-address? block-tower "RUA FLORES 12 - BLOCO C - TORRE D - APTO 34 - CIDADE EXEMPLO - 01234567")))

(deftest an-extra-line-with-other-numbers-is-another-address
  (is (not (choice/same-address? home (str (:matches home) "\nAvenida Outra 99, 76543-210")))))

(deftest a-reformatted-block-and-flat-address-is-the-same-address
  (is (choice/same-address? block-flat "RUA FLORES 12 - BLOCO C - APTO 34 - CIDADE EXEMPLO - CEP 01234567")))

(deftest a-postcode-split-by-a-space-is-the-same-postcode
  (is (choice/same-address? home "Rua Exemplo 123, Apto 4, Bairro Teste, Cidade Exemplo SP, 01234 567")))

(deftest digits-from-any-script-count-as-the-same-numbers
  (doseq [shown ["Rua Exemplo, \uFF11\uFF12\uFF13 - Apto \uFF14, Bairro Teste, Cidade Exemplo - SP, 01234-567"
                 "Rua Exemplo, \u0661\u0662\u0663 - Apto \u0664, Bairro Teste, Cidade Exemplo - SP, 01234-567"]]
    (testing shown
      (is (choice/same-address? home shown)))))

(deftest other-numbers-in-any-script-are-another-address
  (doseq [shown ["Rua Exemplo, 123 - Apto 4\uFF14, Bairro Teste, Cidade Exemplo - SP, 01234-567"
                 "Rua Exemplo, 123 - Apto 4\u0664, Bairro Teste, Cidade Exemplo - SP, 01234-567"
                 "Rua Exemplo, 123 - Apto 4\uD835\uDFD2, Bairro Teste, Cidade Exemplo - SP, 01234-567"
                 "Rua Exemplo, 123 - Apto 4 \u2163, Bairro Teste, Cidade Exemplo - SP, 01234-567"
                 "Rua Exemplo, 123 - Apto 4 \u2463, Bairro Teste, Cidade Exemplo - SP, 01234-567"
                 "Rua Exemplo, 123 - Apto \u2463, Bairro Teste, Cidade Exemplo - SP, 01234-567"
                 "Rua Exemplo, 123 - Apto 4\u00B2, Bairro Teste, Cidade Exemplo - SP, 01234-567"]]
    (testing shown
      (is (not (choice/same-address? home shown))))))

(deftest numbers-moved-to-other-labels-in-an-extra-copy-are-another-address
  (doseq [shown ["Rua Flores 34, Apto 12, Bloco C, Cidade Exemplo, 01234-567 (Rua Flores 12 Apto 34)"
                 "Rua Flores 12, Bloco C, Apto 34, Apto 12, Cidade Exemplo, 01234-567"]]
    (testing shown
      (is (not (choice/same-address? block-flat shown))))))

(def ^:private block-b {:label "Flat" :matches "Rua Flores 12, Bloco B, Apto 34, Cidade Exemplo, 01234-567"})

(deftest a-number-with-a-letter-is-not-the-number-and-a-separate-letter
  (is (not (choice/same-address? block-b "Rua Flores 12B, Bloco, Apto 34, Cidade Exemplo, 01234-567")))
  (is (choice/same-address? {:matches "Rua Flores 12B, Apto 34, Cidade Exemplo, 01234-567"}
                            "RUA FLORES 12B - APTO 34 - CIDADE EXEMPLO - 01234567")))

(deftest a-stray-letter-is-another-address
  (is (not (choice/same-address? home "Rua Exemplo, 123 - Apto 4 B, Bairro Teste, Cidade Exemplo - SP, 01234-567"))))

(def ^:private cyrillic {:label "Home" :matches "улица Ленина 12, Москва, 101000"})

(deftest words-in-any-script-must-match
  (is (choice/same-address? cyrillic "УЛИЦА ЛЕНИНА 12 - МОСКВА - 101000"))
  (doseq [shown ["улица Мира 12, Москва, 101000" "улица Ленина 12, Казань, 101000"]]
    (testing shown
      (is (not (choice/same-address? cyrillic shown)))))
  (is (not (choice/same-address? {:matches "Οδός Αθηνάς 12, 10551"} "Οδός Ερμού 12, 10551"))))

(deftest a-stray-letter-in-any-script-is-another-address
  (doseq [shown ["улица Ленина 12 Б, Москва, 101000" "улица Ленина 12, Москва, 101000 \uD840\uDC00"]]
    (testing shown
      (is (not (choice/same-address? cyrillic shown))))))

(deftest sign-in-uses-the-first-available-password-system-in-configured-order
  (is (match? {:status :chosen :password-system :hermes-vault}
              (choice/sign-in-route [:proton-pass :hermes-vault] #{:hermes-vault})))
  (is (match? {:status :chosen :password-system :proton-pass}
              (choice/sign-in-route [:proton-pass :hermes-vault] #{:hermes-vault :proton-pass}))))

(deftest without-an-available-password-system-the-user-decides
  (is (match? {:status :ask-user :configured [:proton-pass]}
              (choice/sign-in-route [:proton-pass] #{:hermes-vault}))))
