(ns shopping-protocol.logic.address-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [matcher-combinators.matchers :as m]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.logic.address :as address]))

(def ^:private address-words
  {:words {"rua" ["r"] "avenida" ["av"] "alameda" ["al"] "apartamento" ["apto" "ap" "apt"] "apartment" ["apt" "#"]
           "doutor" ["dr"] "drive" ["dr"] "nossa senhora" ["n. sra."] "sem numero" ["s/n" "sn"] "north" ["n"]
           "bloco" ["bl"] "edificio" ["ed"]}
   :states {:brazil {"sao paulo" ["sp"] "rio de janeiro" ["rj"] "alagoas" ["al"]}
            :united-states {"california" ["ca"] "new york" ["ny"] "alabama" ["al"] "texas" ["tx"]
                            "delaware" ["de"]}}
   :countries {"brazil" ["brasil"] "united states" ["usa"] "japan" ["日本"]}})

(defn- check
  "Compare shown text with an address using the test vocabulary."
  [configured shown]
  (address/address-check configured shown address-words))

(def ^:private same {:same-address? true})

(defn- refused
  "A matcher for a refused comparison whose mismatches include the given ones."
  [& mismatches]
  {:same-address? false :mismatches (m/embeds (vec mismatches))})

(def ^:private home
  {:label "Home" :street "Rua Exemplo" :number "123" :complement "Apto 4" :neighbourhood "Bairro Teste"
   :city "Cidade Exemplo" :state "SP" :postcode "01234-567"})

(def ^:private flat
  {:label "Flat" :street "Rua Flores" :number "12" :complement "Bloco C, Apto 34" :city "Cidade Exemplo"
   :postcode "01234-567"})

(deftest a-checkout-address-matches-the-configured-one-in-any-format
  (doseq [shown ["RUA EXEMPLO 123, apto 4 - Bairro Teste - Cidade Exemplo/SP - CEP 01234567"
                 "Rua Exemplo, nº 123, Apto 4\nBairro Teste\nCidade Exemplo SP\n01234 567"
                 "Rua Exemplo, 123 - Apto 4, Bairro Teste, Cidade Exemplo - SP, 01234.567"]]
    (testing shown
      (is (= same (check home shown))))))

(deftest a-different-number-postcode-flat-or-street-is-another-address-named-by-field
  (doseq [[shown field] [["Rua Exemplo, 321 - Apto 4, Bairro Teste, Cidade Exemplo - SP, 01234-567" :number]
                         ["Rua Exemplo, 123 - Apto 4, Bairro Teste, Cidade Exemplo - SP, 01234-999" :postcode]
                         ["Rua Exemplo, 123 - Apto 44, Bairro Teste, Cidade Exemplo - SP, 01234-567" :complement]
                         ["Avenida Outra, 123 - Apto 4, Bairro Longe, Cidade Exemplo - SP, 01234-567" :street]
                         ["Rua Exemplo, 123 - Apto 4, Bairro Teste, Vila Longe - SP, 01234-567" :city]]]
    (testing shown
      (is (match? (refused {:field field :problem :missing}) (check home shown))))))

(deftest an-empty-checkout-text-misses-every-required-field
  (is (= {:same-address? false :mismatches [{:field :street :problem :missing} {:field :number :problem :missing}
                                            {:field :complement :problem :missing} {:field :city :problem :missing}
                                            {:field :postcode :problem :missing}]}
         (check home ""))))

(deftest a-failed-comparison-names-fields-and-problems-never-the-address
  (let [printed (pr-str (check home "Avenida Outra 99, Apto 7 B, Bairro Longe, Cidade Longe - RJ, 76543-210"))]
    (doseq [value (vals home)]
      (is (not (str/includes? (str/lower-case printed) (str/lower-case value))) value))))

(deftest a-different-house-or-flat-number-is-another-address
  (is (= {:same-address? false :mismatches [{:field :number :problem :missing}]}
         (check home "Rua Exemplo, 125 - Apto 4, Bairro Teste, Cidade Exemplo - SP, 01234-567")))
  (is (= {:same-address? false :mismatches [{:field :complement :problem :missing}]}
         (check home "Rua Exemplo, 123 - Apto 5, Bairro Teste, Cidade Exemplo - SP, 01234-567")))
  (is (= {:same-address? false :mismatches [{:field :city :problem :missing}]}
         (check home "Rua Exemplo, 123 - Apto 4, Bairro Teste, Vila Longe - SP, 01234-567"))))

(deftest the-rough-check-finds-each-word-anywhere-so-swaps-and-extra-lines-pass
  (doseq [shown ["Rua Exemplo, 4 - Apto 123, Bairro Teste, Cidade Exemplo - SP, 01234-567"
                 "Rua Exemplo, 123 - Apto 4, Cidade Exemplo - SP, 01234-567\nAvenida Outra 99, 76543-210"
                 "Rua Exemplo, 123 - Apto 4 B, Cidade Exemplo, 01234-567"]]
    (testing shown
      (is (= same (check home shown))))))

(deftest a-street-or-city-must-be-shown-as-one-run-of-its-words
  (let [brazil (assoc home :country "Brasil")]
    (is (= {:same-address? false :mismatches [{:field :street :problem :missing}]}
           (check brazil "Rua Outra 123 Apto 4 Cidade Exemplo SP 01234-567 Brasil")))
    (is (= {:same-address? false :mismatches [{:field :city :problem :missing}]}
           (check brazil "Rua Exemplo 123 Apto 4 Outra Cidade SP 01234-567 Brasil")))
    (is (= {:same-address? false :mismatches [{:field :street :problem :missing}]}
           (check brazil "Exemplo Rua 123 Apto 4 Cidade Exemplo SP 01234-567")))
    (is (= same (check brazil "CEP 01234-567, Cidade Exemplo/SP; R. Exemplo, nº 123, Apto 4")))))

(deftest a-building-name-in-the-complement-is-one-run-while-units-and-numbers-may-move
  (let [tower (assoc home :complement "Edifício Solar das Flores, Bloco C, Apto 4")]
    (doseq [shown ["Rua Exemplo 123, Apto 4, Bloco C, Edificio Solar das Flores, Cidade Exemplo, 01234-567"
                   "Rua Exemplo 123 - Ed. Solar das Flores - Bl C Ap 4 - Cidade Exemplo - 01234567"
                   "Rua Exemplo 123, Edifício Solar das Flores, Apto C, Bloco 4, Cidade Exemplo, 01234-567"]]
      (testing shown
        (is (= same (check tower shown)))))
    (doseq [shown ["Rua Exemplo 123, Apto 4, Bloco C, Edificio Solar Flores, Cidade Exemplo, 01234-567"
                   "Rua Exemplo 123, Apto 4, Bloco C, Edificio Solar das Rosas, Flores, Cidade Exemplo, 01234-567"]]
      (testing shown
        (is (= {:same-address? false :mismatches [{:field :complement :problem :missing}]} (check tower shown)))))))

(deftest a-number-or-letter-after-a-building-name-may-stand-apart-from-it
  (doseq [[building unit] [["Residencial Aurora 2" "2"] ["Residencial Aurora C" "C"]]]
    (testing building
      (is (= same (check (assoc home :complement building)
                         (str "Rua Exemplo 123, " unit " - Residencial Aurora, Cidade Exemplo, 01234-567")))))))

(def ^:private five-digit-house
  {:label "Office" :street "Example Avenue" :number "12345" :city "Town" :state "CA" :postcode "90210"})

(deftest a-house-number-is-found-anywhere-in-the-shown-text
  (doseq [shown ["EXAMPLE AVENUE 12345 - TOWN, CA 90210" "12345 Example Avenue, Town, CA 90210"
                 "Example Avenue 90210, Town CA 12345"]]
    (testing shown
      (is (= same (check five-digit-house shown))))))

(deftest a-house-number-equal-to-the-postcode-is-found-twice
  (let [house (assoc five-digit-house :number "90210")]
    (is (= same (check house "90210\n90210 Example Avenue, Town CA")))
    (is (= {:same-address? false :mismatches [{:field :number :problem :missing} {:field :postcode :problem :missing}]}
           (check house "Example Avenue 12345, Town CA")))))

(deftest the-postcode-may-stand-anywhere-in-the-shown-text
  (is (= same (check home "Rua Exemplo, 123 - Apto 4, Bairro Teste 01234-567, Cidade Exemplo - SP"))))

(deftest digit-groups-are-joined-only-to-find-the-postcode
  (let [hyphenated {:label "Home" :street "Example Street" :number "90-210" :city "Town" :postcode "90210"}]
    (is (= {:same-address? false :mismatches [{:field :number :problem :missing}]}
           (check hyphenated "Example Street, Town 90210")))
    (is (= same (check hyphenated "Example Street 90-210, Town 90210")))
    (is (= same (check (assoc hyphenated :number "12") "Example Street 12, Town 90 210")))))

(deftest a-postcode-with-letters-is-never-joined-so-its-parts-may-stand-anywhere
  (let [lettered {:label "Office" :street "Example Avenue" :number "12" :city "Town" :postcode "AB 1234"}]
    (is (= same (check lettered "Example Avenue 12, Town, 1234 AB")))))

(deftest another-block-letter-is-another-address
  (is (match? (refused {:field :complement :problem :missing})
              (check flat "Rua Flores 12, Bloco B, Apto 34, Cidade Exemplo, 01234-567"))))

(def ^:private tower (assoc flat :complement "Bloco C, Torre D, Apto 34"))

(deftest building-parts-of-the-complement-may-be-shown-in-any-order
  (doseq [shown ["RUA FLORES 12 - BLOCO C - TORRE D - APTO 34 - CIDADE EXEMPLO - 01234567"
                 "Rua Flores 12, Apto 34, Torre D, Bloco C, Cidade Exemplo, 01234-567"]]
    (testing shown
      (is (= same (check tower shown)))))
  (is (= {:same-address? false :mismatches [{:field :complement :problem :missing}]}
         (check tower "Rua Flores 12, Bloco C, Torre E, Apto 34, Cidade Exemplo, 01234-567"))))

(deftest a-reformatted-block-and-flat-address-is-the-same-address
  (is (= same (check flat "RUA FLORES 12 - BLOCO C - APTO 34 - CIDADE EXEMPLO - CEP 01234567"))))

(deftest digits-from-any-script-count-as-the-same-numbers
  (doseq [shown ["Rua Exemplo, \uFF11\uFF12\uFF13 - Apto \uFF14, Bairro Teste, Cidade Exemplo - SP, 01234-567"
                 "Rua Exemplo, \u0661\u0662\u0663 - Apto \u0664, Bairro Teste, Cidade Exemplo - SP, 01234-567"]]
    (testing shown
      (is (= same (check home shown))))))

(deftest other-digits-in-any-script-make-another-number
  (doseq [shown ["Rua Exemplo, 123 - Apto 4\uFF14, Bairro Teste, Cidade Exemplo - SP, 01234-567"
                 "Rua Exemplo, 123 - Apto 4\u0664, Bairro Teste, Cidade Exemplo - SP, 01234-567"
                 "Rua Exemplo, 123 - Apto 4\uD835\uDFD2, Bairro Teste, Cidade Exemplo - SP, 01234-567"]]
    (testing shown
      (is (match? (refused {:field :complement :problem :missing}) (check home shown))))))

(defn- home-with
  "The home address as a checkout shows it, with the given text where the flat is."
  [flat-text]
  (str "Rua Exemplo, 123 - " flat-text ", Bairro Teste, Cidade Exemplo - SP, 01234-567"))

(deftest numerals-that-are-not-decimal-digits-are-read-as-their-digits
  (doseq [numeral ["\u2463" "\u2074" "\u33E3"]]
    (testing (format "U+%04X" (int (first numeral)))
      (is (= same (check home (home-with (str "Apto " numeral)))))))
  (doseq [numeral ["\u2464" "\u2075" "\u33E4" "\u2163"]]
    (testing (format "U+%04X" (int (first numeral)))
      (is (= {:same-address? false :mismatches [{:field :complement :problem :missing}]}
             (check home (home-with (str "Apto " numeral))))))))

(deftest a-number-with-a-letter-is-not-the-number-and-a-separate-letter
  (is (match? (refused {:field :number :problem :missing})
              (check (assoc flat :complement "Bloco B, Apto 34")
                     "Rua Flores 12B, Bloco, Apto 34, Cidade Exemplo, 01234-567")))
  (is (= same (check (assoc flat :number "12B" :complement "Apto 34")
                     "RUA FLORES 12B - APTO 34 - CIDADE EXEMPLO - 01234567"))))

(deftest number-labels-and-stray-letters-do-not-matter
  (doseq [flat-text ["Apto nº 4" "Apto N° 4" "Apto 4 B" "Apto 4 \u0411" "Apto 4 \u03B2"]]
    (testing flat-text
      (is (= same (check home (home-with flat-text))))))
  (doseq [shown ["Rua Exemplo, n° 123, Apto 4, Cidade Exemplo SP, 01234-567"
                 "Rua Exemplo, N. 123, Apto 4, Cidade Exemplo SP, 01234-567"
                 "Rua Exemplo, Nº 123, Apto 4, Cidade Exemplo SP, 01234-567"]]
    (testing shown
      (is (= same (check home shown))))))

(def ^:private moscow {:label "Home" :street "улица Ленина" :number "12" :city "Москва" :postcode "101000"})

(deftest words-in-any-script-must-match
  (is (= same (check moscow "УЛИЦА ЛЕНИНА 12 - МОСКВА - 101000")))
  (is (match? (refused {:field :street :problem :missing}) (check moscow "улица Мира 12, Москва, 101000")))
  (is (match? (refused {:field :city :problem :missing}) (check moscow "улица Ленина 12, Казань, 101000")))
  (is (match? (refused {:field :street :problem :missing})
              (check {:street "Οδός Αθηνάς" :number "12" :city "Αθήνα" :postcode "10551"}
                     "Οδός Ερμού 12, Αθήνα, 10551"))))

(deftest neighbourhood-state-and-country-may-be-left-out-of-the-shown-text
  (is (= same (check home "Rua Exemplo 123, Apto 4, Cidade Exemplo, 01234-567")))
  (is (= same (check (assoc home :country "Brazil") "Rua Exemplo 123, Apto 4, Cidade Exemplo - SP, 01234-567")))
  (is (match? (refused {:field :city :problem :missing})
              (check home "Rua Exemplo 123, Apto 4, Bairro Teste, 01234-567"))))

(deftest another-state-or-country-in-the-shown-text-is-another-address
  (is (= {:same-address? false :mismatches [{:field :state :problem :different}]}
         (check home "Rua Exemplo, 123 - Apto 4, Bairro Teste, Cidade Exemplo - RJ, 01234-567")))
  (is (= {:same-address? false :mismatches [{:field :state :problem :different}]}
         (check home "Rua Exemplo, 123 - Apto 4, Cidade Exemplo - SP, Rio de Janeiro, 01234-567")))
  (is (= {:same-address? false :mismatches [{:field :country :problem :different}]}
         (check (assoc home :country "Brasil") "Rua Exemplo, 123 - Apto 4, Cidade Exemplo, 01234-567, USA")))
  (is (= same (check (assoc home :country "Brasil") "Rua Exemplo, 123 - Apto 4, Cidade Exemplo, 01234-567, Brazil"))))

(deftest a-state-of-another-country-list-is-not-read-as-a-state
  (is (= same (check home "Rua Exemplo, 123 - Apto 4 - Bairro Teste - Cidade Exemplo, 01234-567 CA"))))

(def ^:private differs
  {:same-address? false :mismatches [{:field :state :problem :different}]})

(deftest a-known-country-is-different-from-a-configured-one-outside-the-list
  (is (= {:same-address? false :mismatches [{:field :country :problem :different}]}
         (check (assoc home :country "Exampleland") "Rua Exemplo 123 Apto 4 Cidade Exemplo SP 01234-567 Japan")))
  (is (= same (check (assoc home :country "Exampleland") "Rua Exemplo 123 Apto 4 Cidade Exemplo SP 01234-567"))))

(deftest states-are-read-from-the-configured-country-list-only
  (let [brazil (assoc home :country "Brasil")]
    (is (= differs (check (assoc brazil :state "AL") "Rua Exemplo 123 Apto 4 Cidade Exemplo Alabama 01234-567")))
    (is (= same (check (assoc brazil :state "AL") "Rua Exemplo 123 Apto 4 Cidade Exemplo Alagoas 01234-567")))
    (is (= same (check brazil "Rua Exemplo 123 Apto 4 Cidade Exemplo SP 01234-567 DE TX")))
    (is (= differs (check (assoc brazil :state "Exampleshire") "Rua Exemplo 123 Apto 4 Cidade Exemplo SP 01234-567"))))
  (let [usa (assoc five-digit-house :country "USA")]
    (is (= differs (check usa "12345 Example Avenue, Town TX 90210")))
    (is (= same (check usa "12345 Example Avenue, Town CA 90210 SP RJ")))))

(deftest without-a-known-country-the-lists-holding-the-state-decide
  (is (= differs (check home "Rua Exemplo 123 Apto 4 Cidade Exemplo RJ 01234-567")))
  (is (= same (check home "Rua Exemplo 123 Apto 4 Cidade Exemplo SP 01234-567 DE")))
  (is (= same (check (assoc home :state "AL") "Rua Exemplo 123 Apto 4 Cidade Exemplo Alabama 01234-567")))
  (is (= same (check (assoc home :state "Exampleshire") "Rua Exemplo 123 Apto 4 Cidade Exemplo SP 01234-567")))
  (is (= same (check (assoc home :state "Exampleshire" :country "Exampleland")
                     "Rua Exemplo 123 Apto 4 Cidade Exemplo SP 01234-567"))))

(deftest state-abbreviations-count-only-for-the-state
  (let [capital (assoc home :city "São Paulo" :state "SP")]
    (is (= same (check capital "Rua Exemplo 123, Apto 4, São Paulo - SP, 01234-567")))
    (is (match? (refused {:field :city :problem :missing}) (check capital "Rua Exemplo 123, Apto 4, SP, 01234-567")))
    (is (= same (check (assoc capital :state "São Paulo") "Rua Exemplo 123, Apto 4, São Paulo - SP, 01234-567")))
    (is (= same (check (assoc capital :state "Sao Paulo") "Rua Exemplo 123, Apto 4, São Paulo/São Paulo 01234567")))))

(deftest abbreviations-match-their-full-words-in-both-directions
  (doseq [[configured shown] [["Rua Exemplo" "R. Exemplo"] ["R. Exemplo" "RUA EXEMPLO"] ["Avenida Exemplo" "Av Exemplo"]
                              ["Rua Dr. Exemplo" "Rua Doutor Exemplo"] ["Rua Doutor Exemplo" "R. Dr. Exemplo"]
                              ["Rua Nossa Senhora da Penha" "R. N. Sra. da Penha"] ["Example Drive" "Example Dr"]]]
    (testing configured
      (is (= same (check (assoc home :street configured) (str shown ", 123 - Apto 4, Cidade Exemplo, 01234-567")))))))

(deftest an-ambiguous-abbreviation-never-turns-one-full-word-into-another
  (is (match? (refused {:field :street :problem :missing})
              (check (assoc home :street "Doutor Exemplo") "Drive Exemplo, 123 - Apto 4, Cidade Exemplo, 01234-567")))
  (is (match? (refused {:field :complement :problem :missing})
              (check (assoc home :complement "Apartment 4")
                     "Rua Exemplo, 123 - Apartamento 4, Cidade Exemplo, 01234-567"))))

(deftest a-house-without-a-number-is-written-in-any-of-its-forms
  (doseq [number-text ["S/N" "sem número" "SN"]]
    (testing number-text
      (is (= same (check (assoc home :number "s/n")
                         (str "Rua Exemplo, " number-text " - Apto 4, Cidade Exemplo, 01234-567"))))))
  (is (match? (refused {:field :number :problem :missing})
              (check (assoc home :number "s/n") "Rua Exemplo 12, Apto 4, Cidade Exemplo, 01234-567"))))

(deftest a-field-without-letters-or-digits-never-matches
  (is (match? (refused {:field :complement :problem :missing})
              (check (assoc home :complement "---") "Rua Exemplo, 123, Cidade Exemplo, 01234-567"))))

(deftest a-field-needs-a-letter-or-digit
  (is (true? (address/field-text? "Rua Exemplo")))
  (is (true? (address/field-text? "千代田")))
  (is (true? (address/field-text? "#4")))
  (doseq [value ["" "  " "---" "〒" "#" "# #" nil 42]]
    (is (false? (address/field-text? value)) (pr-str value))))

(deftest an-abbreviation-may-be-the-unit-sign
  (is (true? (address/word-text? "#")))
  (is (true? (address/word-text? "apt")))
  (doseq [value ["" "---" "〒" nil 42]]
    (is (false? (address/word-text? value)) (pr-str value))))

(def ^:private tokyo
  {:label "Home" :street "千代田" :number "1-2-3" :city "千代田区" :state "東京都" :postcode "100-0001" :country "日本"})

(deftest a-japanese-address-matches-in-its-written-forms
  (doseq [shown ["〒100-0001 東京都千代田区千代田1丁目2番3号" "〒100-0001 東京都千代田区千代田一丁目二番三号"
                 "〒100-0001 東京千代田区千代田1丁目2-3" "日本 〒１００-０００１ 東京都 千代田区 千代田 1-2-3"
                 "1000001 東京都千代田区千代田1丁目2番地3号"]]
    (testing shown
      (is (= same (check tokyo shown))))))

(deftest kanji-numerals-from-ten-on-are-read-as-numbers
  (is (= same (check (assoc tokyo :number "12-20-23") "〒100-0001 東京都千代田区千代田十二丁目二十番二十三号"))))

(deftest kanji-numerals-up-to-thousands-are-read-whole-before-chome-ban-and-go
  (doseq [[number shown] [["1-101-3" "〒100-0001 東京都千代田区千代田一丁目百一番三号"]
                          ["1-110-3" "〒100-0001 東京都千代田区千代田一丁目百十番三号"]
                          ["1-2345-3" "〒100-0001 東京都千代田区千代田一丁目二千三百四十五番三号"]
                          ["1-1000-3" "〒100-0001 東京都千代田区千代田一丁目千番地三号"]
                          ["1-9999-3" "〒100-0001 東京都千代田区千代田一丁目九千九百九十九番三号"]]]
    (testing shown
      (is (= same (check (assoc tokyo :number number) shown)))))
  (is (= same (check (assoc tokyo :complement "101号室") "〒100-0001 東京都千代田区千代田一丁目二番三号 百一号室")))
  (is (= same (check (assoc tokyo :complement "百一号室") "〒100-0001 東京都千代田区千代田一丁目二番三号 101号室"))))

(deftest a-kanji-numeral-is-never-read-from-its-last-characters-only
  (doseq [[number shown] [["2-1-3" "〒100-0001 東京都千代田区千代田二丁目百一番三号"]
                          ["2-10-3" "〒100-0001 東京都千代田区千代田二丁目百十番三号"]
                          ["2-11-3" "〒100-0001 東京都千代田区千代田二丁目一一番三号"]
                          ["2-1-3" "〒100-0001 東京都千代田区千代田二丁目一万一番三号"]]]
    (testing shown
      (is (= {:same-address? false :mismatches [{:field :number :problem :missing}]}
             (check (assoc tokyo :number number) shown))))))

(deftest a-kanji-zero-after-thousands-or-hundreds-holds-an-empty-place
  (doseq [[number numeral] [["1-2001-3" "二千零一"] ["1-1005-3" "千零五"] ["1-105-3" "百零五"]]]
    (testing numeral
      (is (= same (check (assoc tokyo :number number)
                         (str "〒100-0001 東京都千代田区千代田一丁目" numeral "番三号"))))))
  (doseq [[number numeral] [["2-10-3" "一零"] ["2-1-3" "零一"] ["2-1-3" "一千零"]]]
    (testing numeral
      (is (= {:same-address? false :mismatches [{:field :number :problem :missing}]}
             (check (assoc tokyo :number number)
                    (str "〒100-0001 東京都千代田区千代田二丁目" numeral "番三号")))))))

(deftest a-japanese-address-with-other-numbers-or-places-is-another-address
  (doseq [[shown field] [["〒100-0001 東京都千代田区千代田1丁目2番4号" :number]
                         ["〒100-0001 東京都中央区千代田1丁目2番3号" :city]
                         ["〒100-0002 東京都千代田区千代田1丁目2番3号" :postcode]]]
    (testing shown
      (is (match? (refused {:field field :problem :missing}) (check tokyo shown))))))

(deftest japanese-characters-are-compared-one-by-one-so-a-field-is-found-or-missing
  (is (match? (refused {:field :street :problem :missing})
              (check (assoc tokyo :street "丸の内") "〒100-0001 東京都千代田区千代田1丁目2番3号")))
  (is (match? (refused {:field :complement :problem :missing})
              (check (assoc tokyo :complement "ガーデン101") "〒100-0001 東京都千代田区千代田1丁目2番3号 カーデン101"))))

(deftest a-dropped-place-suffix-is-never-another-suffix
  (is (match? (refused {:field :city :problem :missing})
              (check (assoc tokyo :city "府中市" :street "本町") "〒100-0001 東京都府中町本町1丁目2番3号"))))

(deftest a-romaji-address-may-leave-out-its-suffixes
  (is (= same (check {:street "Chiyoda" :number "1-2-3" :city "Chiyoda-ku" :state "Tokyo-to" :postcode "100-0001"}
                     "1-chome 2-3 Chiyoda, Chiyoda Ku, Tokyo 100-0001"))))

(deftest a-japanese-street-and-a-city-without-its-suffix-are-both-found
  (is (= same (check (dissoc tokyo :country) "〒100-0001 東京都 千代田区 千代田 千代田1-2-3")))
  (is (= {:same-address? false :mismatches [{:field :city :problem :missing}]}
         (check (dissoc tokyo :country) "〒100-0001 東京都 千代田 千代田1-2-3"))))

(deftest a-neighbourhood-named-like-the-city-takes-nothing-from-it
  (is (= same (check (assoc home :neighbourhood "Cidade Exemplo")
                     "Rua Exemplo 123, Apto 4, Cidade Exemplo SP, 01234567"))))

(deftest country-initials-or-any-other-extra-words-do-not-matter
  (doseq [shown ["123 Example Avenue, Town CA 90210 U.S.A." "123 Example Avenue, Town CA 90210 USA"]]
    (is (= same (check (assoc five-digit-house :number "123" :country "United States") shown)) shown)))

(deftest a-state-name-inside-a-configured-field-is-never-another-state
  (is (= same (check (assoc home :street "Rua Rio de Janeiro")
                     "Rua Rio de Janeiro 123, Apto 4, Cidade Exemplo - SP, 01234-567")))
  (is (= same (check (assoc home :street "Alameda Exemplo" :state "Rio de Janeiro")
                     "Al. Exemplo 123, Apto 4, Cidade Exemplo - RJ, 01234-567")))
  (is (= {:same-address? false :mismatches [{:field :state :problem :different}]}
         (check (assoc home :street "Rua Alagoas") "Rua Alagoas 123, Apto 4, Cidade Exemplo - AL, 01234-567"))))

(deftest a-long-repetitive-text-is-checked-at-once
  (let [started (System/nanoTime)
        shown (apply str (repeat 5000 "Rua Exemplo 125, Apto 5, Cidade Exemplo - RJ, 01234-567 "))]
    (is (= {:same-address? false :mismatches [{:field :number :problem :missing} {:field :complement :problem :missing}
                                              {:field :state :problem :different}]}
           (check home shown)))
    (is (> 3000 (quot (- (System/nanoTime) started) 1000000)))))
