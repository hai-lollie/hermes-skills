(ns shopping-protocol.command-flow-test
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [matcher-combinators.matchers :as m]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.plugin.cli :as cli])
  (:import [java.nio.channels FileChannel]
           [java.nio.file Files OpenOption StandardOpenOption]
           [java.nio.file.attribute FileAttribute PosixFilePermissions]
           [java.time OffsetDateTime]))

(def ^:dynamic *workspace* nil)

(defn- delete-tree!
  "Delete a directory and everything below it."
  [root]
  (doseq [file (reverse (file-seq (io/file root)))]
    (io/delete-file file true)))

(use-fixtures :each
  (fn [test]
    (let [root (str (Files/createTempDirectory "shopping-protocol-cli" (make-array FileAttribute 0)))]
      (try
        (binding [*workspace* root] (test))
        (finally (delete-tree! root))))))

(def ^:private local-settings
  {:site-allowlist ["shop.example"]
   :credit-cards [{:ending "0000" :max-spend-month 300 :max-spend-currency "BRL"
                   :bank-mcp {:server "example-bank" :tools ["card_transactions" "card_bills"]}}
                  {:ending "1111"}]
   :delivery-addresses [{:label "Home" :street "Example Street" :number "12" :neighbourhood "Sample District"
                         :city "Sample City" :postcode "00000-000"}]
   :timezone "America/Sao_Paulo"})

(defn- install!
  "Write the public config and, when given, a local override into the workspace; return the config path."
  ([] (install! local-settings))
  ([local]
   (spit (str *workspace* "/config.edn")
         (pr-str (assoc (edn/read-string (slurp "config.edn")) :ledger-file (str *workspace* "/private/ledger.edn"))))
   (when local (spit (str *workspace* "/config.local.edn") (pr-str local)))
   (str *workspace* "/config.edn")))

(def ^:private quiet-effects
  {:certificate-check! (fn [{:keys [host]}] {:certificate :valid :host host :days-left 60})
   :now! (constantly "2026-12-26T12:00:00-03:00")
   :pass-cli-installed?! (constantly true)})

(def ^:private card-code-settings
  (-> local-settings
      (assoc-in [:credit-cards 0 :proton-pass-item] {:vault "Example Vault" :item "Example Card"})
      (assoc :card-fields {"shop.example" {:page-origins ["https://www.shop.example"]
                                           :field-origin "https://fields.example"
                                           :selector "#securityCode"}})))

(def ^:private kettle-order
  {:item "Kettle EK-100" :quantity 1 :seller "Example Store" :item-price 199.90M :shipping 0M :total 199.90M
   :arrival-date "2026-12-30" :address "Home" :card-ending "0000" :invoice-name "Example Buyer" :installments 1
   :currency "BRL" :payment-method :credit-card :site "shop.example"})

(def ^:private review-page "https://www.shop.example/checkout/review")

(def ^:private card-code-fill
  {:command :fill-card-code :site "shop.example" :card-ending "0000" :purpose "Pay order 1"
   :approval {:asked-at "2026-12-26T11:50:00-03:00" :answer :yes :answered-at "2026-12-26T11:55:00-03:00"}
   :approved-order kettle-order :current-order kettle-order :page-url review-page})

(defn- answer!
  "Run one command through cli/answer! with quiet effects and return what it printed, read back as EDN."
  ([config options] (answer! config options {}))
  ([config options effects]
   (edn/read-string (with-out-str (cli/answer! config options (merge quiet-effects effects))))))

(deftest a-fresh-install-names-every-key-to-set
  (is (match? {:ready? false
               :problems (m/in-any-order [{:key [:site-allowlist]} {:key [:credit-cards]}
                                          {:key [:delivery-addresses]} {:key [:timezone] :problem :required}])}
              (answer! (install! nil) {:command :check-config}))))

(deftest a-configured-install-is-ready
  (is (= {:ready? true :problems []} (answer! (install!) {:command :check-config}))))

(deftest the-example-local-config-is-ready
  (is (= {:ready? true :problems []}
         (answer! (install! (edn/read-string (slurp "config.local.example.edn"))) {:command :check-config}))))

(deftest commands-wait-until-the-config-is-ready
  (is (match? {:error :config-not-ready :problems [{:key [:site-allowlist] :problem :required}]}
              (answer! (install! (dissoc local-settings :site-allowlist)) {:command :choose-card}))))

(deftest a-local-config-of-the-wrong-shape-is-named-by-key-never-an-internal-error
  (is (= {:ready? false :problems [{:key [:card-fields] :problem :not-a-map}]}
         (answer! (install! (assoc local-settings :card-fields "shop.example")) {:command :check-config})))
  (is (= {:error :config-not-ready :problems [{:key [:password-systems] :problem :not-a-vector}]}
         (answer! (install! (assoc local-settings :password-systems :proton-pass)) {:command :choose-card}))))

(deftest buying-needs-an-allowlisted-https-site-with-a-valid-certificate
  (let [config (install!)]
    (is (match? {:allowed? true :certificate {:certificate :valid}}
                (answer! config {:command :check-site :url "https://www.shop.example/p/1"})))
    (is (match? {:allowed? false :reason :not-on-allowlist :certificate m/absent}
                (answer! config {:command :check-site :url "https://other.example/p/1"})))
    (is (match? {:allowed? false :reason :bad-certificate :certificate {:certificate :expired}}
                (answer! config {:command :check-site :url "https://shop.example/p/1"}
                         {:certificate-check! (constantly {:certificate :expired :host "shop.example"})})))))

(deftest an-allowlist-entry-allows-every-host-below-it-through-check-site
  (let [config (install! (assoc local-settings :site-allowlist ["shop.example" "platform.example"]))]
    (is (= {:ready? true :problems []} (answer! config {:command :check-config})))
    (is (match? {:allowed? true :host "customer.bucket.platform.example" :allowlist-entry "platform.example"
                 :certificate {:certificate :valid :host "customer.bucket.platform.example"}}
                (answer! config {:command :check-site :url "https://customer.bucket.platform.example/p/1"})))))

(deftest prices-are-totalled-per-payment-method-against-the-maximum
  (is (match? {:verdict :over-max :currency "BRL" :card {:total 320.00M} :pix {:total 290.00M :within-max? true}}
              (answer! (install!) {:command :price-total
                                   :offer {:card-price 300 :pix-price 270 :shipping 20 :currency "BRL"}
                                   :max-total 300 :max-currency "BRL"}))))

(deftest without-a-maximum-prices-go-to-the-user-first
  (is (match? {:verdict :confirm-prices-with-user}
              (answer! (install!) {:command :price-total :offer {:card-price 300}}))))

(deftest a-maximum-that-is-not-a-number-is-refused
  (is (= {:error :invalid-price :field :max-total}
         (answer! (install!) {:command :price-total :offer {:card-price 300 :currency "BRL"}
                              :max-total "300" :max-currency "BRL"}))))

(deftest sellers-are-ranked-with-the-configured-thresholds
  (is (match? {:sellers [{:seller-name "Busy"} {:seller-name "Tiny" :flags [:low-volume]}]}
              (answer! (install!) {:command :rank-sellers :sellers [{:seller-name "Tiny" :sales 3 :stars 5.0}
                                                                    {:seller-name "Busy" :sales 9000 :stars 4.7}]}))))

(deftest sellers-are-weighed-with-the-default-prior-sales
  (is (match? {:sellers [{:seller-name "Big"} {:seller-name "New100"}
                         {:seller-name "Odd" :flags [:invalid-reputation]}]}
              (answer! (install!) {:command :rank-sellers :sellers [{:seller-name "Odd" :sales 500 :stars 49.0}
                                                                    {:seller-name "New100" :sales 100 :stars 5.0}
                                                                    {:seller-name "Big" :sales 25000 :stars 4.9}]}))))

(deftest the-card-and-address-come-from-config
  (let [config (install!)]
    (is (match? {:status :ask-user :card-endings ["0000" "1111"]} (answer! config {:command :choose-card})))
    (is (match? {:status :chosen :card {:ending "1111"}} (answer! config {:command :choose-card :card-ending "1111"})))
    (is (match? {:status :chosen :address-label "Home"} (answer! config {:command :choose-address})))))

(deftest asking-for-a-card-prints-only-the-endings
  (is (match? (m/equals {:status :ask-user :card-endings ["0000" "1111"]})
              (answer! (install!) {:command :choose-card}))))

(deftest a-chosen-card-shows-its-bank-mcp-and-never-its-vault-item
  (let [config (install! card-code-settings)]
    (is (match? {:status :chosen
                 :card (m/equals {:ending "0000" :max-spend-month 300 :max-spend-currency "BRL"
                                  :bank-mcp {:server "example-bank" :tools ["card_transactions" "card_bills"]}})}
                (answer! config {:command :choose-card :card-ending "0000"})))
    (is (match? {:status :chosen :card (m/equals {:ending "1111"})}
                (answer! config {:command :choose-card :card-ending "1111"})))))

(deftest choosing-an-address-never-prints-the-address-itself
  (is (not (str/includes? (with-out-str (cli/answer! (install!) {:command :choose-address} quiet-effects))
                          "Example Street"))))

(deftest the-checkout-address-is-compared-with-the-chosen-one-field-by-field
  (let [config (install!)]
    (is (= {:address-label "Home" :same-address? true}
           (answer! config {:command :check-address :label "Home"
                            :shown "EXAMPLE STREET 12 - Sample District - Sample City - 00000000"})))
    (is (= {:address-label "Home" :same-address? false
            :mismatches [{:field :number :problem :missing} {:field :city :problem :missing}
                         {:field :postcode :problem :missing}]}
           (answer! config {:command :check-address :label "Home" :shown "Example Street 13, Sample District"})))))

(deftest a-failed-address-check-prints-fields-and-problems-never-the-address
  (let [printed (with-out-str (cli/answer! (install!) {:command :check-address :label "Home"
                                                       :shown "Other Street 99, Other District, 11111-111"}
                                           quiet-effects))]
    (is (match? {:same-address? false} (edn/read-string printed)))
    (doseq [text ["Example" "Sample" "Other" "00000" "11111" "99"]]
      (is (not (str/includes? printed text)) text))))

(def ^:private sao-paulo-flat
  {:label "Home" :street "Rua Doutor Exemplo" :number "123" :complement "Apto 4" :city "São Paulo" :state "SP"
   :postcode "01234-567" :country "Brasil"})

(deftest the-shipped-address-words-read-abbreviations-states-and-countries
  (let [config (install! (assoc local-settings :delivery-addresses [sao-paulo-flat]))
        check #(:same-address? (answer! config {:command :check-address :shown %}))]
    (doseq [shown ["R. Dr. Exemplo, 123 - Ap. 4 - São Paulo/SP - 01234567"
                   "RUA DOUTOR EXEMPLO Nº 123 APARTAMENTO 4, SAO PAULO - SÃO PAULO, CEP 01234-567, BRAZIL"]]
      (is (true? (check shown)) shown))
    (doseq [shown ["R. Dr. Exemplo, 123 - Ap. 4 - SP - 01234567" "R. Dr. Exemplo, 123 - Ap. 4 - São Paulo/RJ - 01234567"
                   "Rua Drive Exemplo, 123 - Ap. 4 - São Paulo/SP - 01234567"
                   "R. Dr. Exemplo, 123 - Ap. 4 - São Paulo/SP - 01234567, Japan"]]
      (is (false? (check shown)) shown))))

(deftest a-local-config-extends-the-shipped-address-words
  (let [lane (assoc sao-paulo-flat :street "Travessa Exemplo" :complement "Bloco 4")
        shown "Tr. Exemplo, 123 - Bl. 4 - São Paulo/SP - 01234567"]
    (is (false? (:same-address? (answer! (install! (assoc local-settings :delivery-addresses [lane]))
                                         {:command :check-address :shown shown}))))
    (is (true? (:same-address? (answer! (install! (assoc local-settings :delivery-addresses [lane]
                                                         :address-words {:words {"travessa" ["tr"]}}))
                                        {:command :check-address :shown shown}))))))

(def ^:private readme-address
  {:label "Home" :street "Rua Exemplo" :number "123" :complement "Apto 4" :neighbourhood "Bairro Exemplo"
   :city "Cidade Exemplo" :state "SP" :postcode "00000-000" :country "Brasil"})

(deftest the-readme-table-of-accepted-and-refused-checkout-addresses-holds
  (let [config (install! (assoc local-settings :delivery-addresses [readme-address]))]
    (doseq [[shown expected]
            [["R. Exemplo, 123 - Ap. 4 - Bairro Exemplo - Cidade Exemplo/SP - 00000000" {:same-address? true}]
             ["RUA EXEMPLO Nº 123 APARTAMENTO 4, CIDADE EXEMPLO, CEP 00000-000" {:same-address? true}]
             ["Rua Exemplo, 125 - Apto 4, Cidade Exemplo, 00000-000" {:mismatches [{:field :number :problem :missing}]}]
             ["Rua Exemplo, 123 - Apto 5, Cidade Exemplo, 00000-000"
              {:mismatches [{:field :complement :problem :missing}]}]
             ["Avenida Outra, 123 - Apto 4, Cidade Exemplo, 00000-000"
              {:mismatches [{:field :street :problem :missing}]}]
             ["Rua Exemplo, 123 - Apto 4, Vila Longe, 00000-000" {:mismatches [{:field :city :problem :missing}]}]
             ["Rua Exemplo, 123 - Apto 4, Cidade Exemplo, 11111-111"
              {:mismatches [{:field :postcode :problem :missing}]}]
             ["Rua Exemplo, 123 - Apto 4, Cidade Exemplo/RJ, 00000-000"
              {:mismatches [{:field :state :problem :different}]}]
             ["Rua Exemplo, 123 - Apto 4, SP, 00000-000" {:mismatches [{:field :city :problem :missing}]}]]]
      (testing shown
        (is (match? (m/equals (merge {:address-label "Home" :same-address? (not (:mismatches expected))} expected))
                    (answer! config {:command :check-address :shown shown})))))))

(defn- in-turkish!
  "Run work with tr-TR as the JVM's default locale, restoring the previous one afterwards."
  [work]
  (let [before (java.util.Locale/getDefault)]
    (java.util.Locale/setDefault (java.util.Locale/forLanguageTag "tr-TR"))
    (try (work) (finally (java.util.Locale/setDefault before)))))

(deftest an-upper-case-host-with-an-i-is-allowed-under-a-turkish-locale
  (let [config (install! (assoc local-settings :site-allowlist ["example.it"]))]
    (in-turkish!
     #(is (match? {:allowed? true :allowlist-entry "example.it" :certificate {:certificate :valid}}
                  (answer! config {:command :check-site :url "HTTPS://SHOP.EXAMPLE.IT/ITEM"}))))))

(deftest an-upper-case-checkout-address-matches-under-a-turkish-locale
  (let [config (install! (assoc local-settings :delivery-addresses [readme-address]))]
    (in-turkish!
     #(is (= {:address-label "Home" :same-address? true}
             (answer! config {:command :check-address
                              :shown "RUA EXEMPLO 123 APTO 4 CIDADE EXEMPLO SP 00000-000 BRASIL"}))))))

(deftest an-address-label-is-chosen-in-any-case-under-a-turkish-locale
  (let [office (assoc readme-address :label "Office")
        config (install! (assoc local-settings :delivery-addresses [readme-address office]))]
    (in-turkish!
     (fn []
       (is (match? {:status :chosen :address-label "Home"} (answer! config {:command :choose-address :label "HOME"})))
       (is (match? {:status :chosen :address-label "Office"}
                   (answer! config {:command :choose-address :label "OFFICE"})))))))

(deftest bank-statuses-and-titles-in-capitals-are-read-under-a-turkish-locale
  (let [order {:total "99.90" :placed-at "2026-12-26T12:00:00Z" :currency "BRL" :merchant "Livraria Exemplo"}
        charge {:id "a" :amount "99.90" :at "2026-12-26T12:01:00Z" :currency "BRL" :title "LIVRARIA EXEMPLO"}
        config (install!)]
    (in-turkish!
     (fn []
       (is (= {:verdict :authorized-not-posted :charge-ids ["a"]}
              (answer! config {:command :settlement-check :order order
                               :charges [(assoc charge :status "PENDING")]})))
       (is (= {:verdict :settled :charge-ids ["a"]}
              (answer! config {:command :settlement-check :order order
                               :charges [(assoc charge :status "SETTLED")]})))))))

(deftest address-labels-differing-only-in-case-are-duplicates-under-a-turkish-locale
  (doseq [[label other] [["Itens" "ITENS"] ["Livros" "LIVROS"]]]
    (testing other
      (let [config (install! (assoc local-settings :delivery-addresses [(assoc readme-address :label label)
                                                                        (assoc readme-address :label other)]))]
        (in-turkish!
         #(is (= {:ready? false :problems [{:key [:delivery-addresses] :problem :duplicate-labels}]}
                 (answer! config {:command :check-config}))))))))

(deftest the-shipped-state-and-country-lists-follow-the-configured-country
  (let [check #(:mismatches (answer! (install! (assoc local-settings :delivery-addresses [%1])) {:command :check-address
                                                                                                 :shown %2}))
        brazil (assoc readme-address :country "Brasil")]
    (is (= [{:field :country :problem :different}]
           (check (assoc brazil :country "Exampleland")
                  "Rua Exemplo 123 Apto 4 Cidade Exemplo SP 00000-000 Japan")))
    (is (= [{:field :state :problem :different}]
           (check (assoc brazil :state "AL") "Rua Exemplo 123 Apto 4 Cidade Exemplo Alabama 00000-000 Brasil")))
    (is (nil? (check (assoc brazil :state "AL") "Rua Exemplo 123 Apto 4 Cidade Exemplo Alagoas 00000-000 Brasil")))
    (is (nil? (check brazil "Rua Exemplo 123 Apto 4 Cidade Exemplo SP 00000-000 DE IN OR ME")))
    (is (nil? (check (dissoc (assoc brazil :state "Exampleshire") :country)
                     "Rua Exemplo 123 Apto 4 Cidade Exemplo SP 00000-000")))))

(deftest a-street-or-city-borrowing-words-from-another-field-is-refused
  (let [config (install! (assoc local-settings :delivery-addresses [(assoc readme-address :country "Brasil")]))
        check #(:mismatches (answer! config {:command :check-address :shown %}))]
    (is (= [{:field :street :problem :missing}]
           (check "Rua Outra 123 Apto 4 Cidade Exemplo SP 00000-000 Brasil")))
    (is (= [{:field :city :problem :missing}]
           (check "Rua Exemplo 123 Apto 4 Outra Cidade SP 00000-000 Brasil")))
    (is (nil? (check "Rua Exemplo, n° 123, Apto nº 4, Cidade Exemplo SP 00000-000")))
    (is (nil? (check "Rua Exemplo, 4 - Apto 123, Cidade Exemplo - SP, 00000-000")))))

(deftest a-local-abbreviation-for-a-shipped-word-keeps-the-shipped-ones
  (let [config (install! (assoc local-settings :delivery-addresses [readme-address]
                                :address-words {:words {"rua" ["ru"]}}))]
    (doseq [street ["R." "Ru" "Rua"]]
      (is (= {:address-label "Home" :same-address? true}
             (answer! config {:command :check-address
                              :shown (str street " Exemplo, 123 - Apto 4 - Cidade Exemplo - 00000-000")}))
          street))
    (is (= {:ready? true :problems []} (answer! config {:command :check-config})))))

(deftest the-rough-check-reads-number-labels-country-initials-and-flat-parts-in-any-order
  (let [brazil (assoc readme-address :complement "Bloco C, Apto 4")
        usa {:label "Home" :street "Example Street" :number "123" :city "Sample City" :state "CA"
             :postcode "90210" :country "United States"}]
    (doseq [[address shown] [[brazil "Rua Exemplo, n° 123, Apto nº 4, Bloco C, Cidade Exemplo SP, 00000-000"]
                             [brazil "Rua Exemplo, N. 123, Bl. C, Ap. 4, Cidade Exemplo, 00000000"]
                             [usa "123 Example St, Sample City CA 90210 U.S.A."]]]
      (testing shown
        (is (= {:address-label "Home" :same-address? true}
               (answer! (install! (assoc local-settings :delivery-addresses [address]))
                        {:command :check-address :shown shown})))))))

(def ^:private tokyo-flat
  {:label "Home" :street "千代田" :number "1-2-3" :complement "101号室" :city "千代田区" :state "東京都"
   :postcode "100-0001" :country "日本"})

(deftest the-shipped-address-words-read-a-japanese-address
  (let [config (install! (assoc local-settings :delivery-addresses [tokyo-flat]))
        check #(:same-address? (answer! config {:command :check-address :shown %}))]
    (doseq [shown ["〒100-0001 東京都千代田区千代田一丁目二番三号 101号室" "日本 〒100-0001 東京 千代田区 千代田 1-2-3 101号室"]]
      (is (true? (check shown)) shown))
    (doseq [shown ["〒100-0001 東京都千代田区千代田一丁目二番三号 102号室" "〒100-0001 東京都千代田区千代田一丁目二番三号"]]
      (is (false? (check shown)) shown))))

(deftest an-address-still-written-as-one-text-stops-every-command-until-it-is-split
  (let [config (install! (assoc local-settings :delivery-addresses
                                [{:label "Home" :matches "Example Street 12, Sample District, 00000-000"}]))]
    (is (match? {:error :config-not-ready
                 :problems (m/embeds [{:key [:delivery-addresses 0 :matches] :problem :replaced-by-fields}])}
                (answer! config {:command :check-address :shown "Example Street 12"})))))

(deftest address-words-or-a-sign-only-field-in-the-local-file-are-named-by-check-config
  (doseq [[local problem] [[(assoc local-settings :address-words '(:words {} :states {} :countries {}))
                            {:key [:address-words] :problem :not-a-map}]
                           [(assoc local-settings :address-words [:words {}])
                            {:key [:address-words] :problem :not-a-map}]
                           [(assoc-in local-settings [:delivery-addresses 0 :street] "#")
                            {:key [:delivery-addresses 0 :street] :problem :not-text}]]]
    (testing (pr-str problem)
      (is (= {:ready? false :problems [problem]} (answer! (install! local) {:command :check-config}))))))

(deftest a-local-file-that-blanks-the-address-words-is-not-ready
  (doseq [[words problem] [[nil {:key [:address-words] :problem :not-a-map}]
                           [{:words nil} {:key [:address-words :words] :problem :not-a-map}]
                           [{:states nil} {:key [:address-words :states] :problem :not-a-map}]
                           [{:countries nil} {:key [:address-words :countries] :problem :not-a-map}]]]
    (testing (pr-str words)
      (is (= {:ready? false :problems [problem]}
             (answer! (install! (assoc local-settings :address-words words)) {:command :check-config}))))))

(deftest a-state-list-named-by-a-number-stops-check-config-and-check-address
  (let [config (install! (assoc local-settings :delivery-addresses [(assoc readme-address :state "XP")]
                                :address-words {:states {42 {"example province" ["xp"]}}}))
        problems {:ready? false :problems [{:key [:address-words :states 2] :problem :not-a-country-name}]}]
    (is (= problems (answer! config {:command :check-config})))
    (is (= {:error :config-not-ready :problems (:problems problems)}
           (answer! config {:command :check-address :shown "Rua Exemplo 123 Apto 4 Cidade Exemplo XP 00000-000"})))))

(deftest a-local-abbreviation-that-is-another-full-word-stops-every-command
  (let [config (install! (assoc local-settings :address-words {:words {"rua" ["avenida"]}}))
        answer (answer! config {:command :check-config})]
    (is (match? {:ready? false :problems [{:key [:address-words :words #(nat-int? %)] :problem :another-full-word}]}
                answer))
    (is (not (str/includes? (pr-str answer) "avenida"))))
  (is (= {:ready? true :problems []} (answer! (install!) {:command :check-config}))))

(deftest sign-in-follows-the-configured-password-system-order
  (let [config (install!)
        no-pass-cli {:pass-cli-installed?! (constantly false)}]
    (is (match? {:status :chosen :password-system :proton-pass} (answer! config {:command :sign-in-route})))
    (is (match? {:status :chosen :password-system :hermes-vault}
                (answer! config {:command :sign-in-route} no-pass-cli)))
    (is (match? {:status :ask-user}
                (answer! config {:command :sign-in-route :unavailable [:hermes-vault]} no-pass-cli)))))

(deftest the-final-click-needs-a-fresh-yes-to-the-same-order
  (let [config (install!)
        order kettle-order
        approval {:asked-at "2026-12-26T11:50:00-03:00" :answer :yes :answered-at "2026-12-26T11:55:00-03:00"}
        late-approval (assoc approval :asked-at "2026-12-26T11:00:00-03:00" :answered-at "2026-12-26T11:20:00-03:00")
        check {:command :approval-check :approval approval :approved-order order :current-order order
               :page-url review-page}]
    (is (match? {:approval {:status :approved} :click? true}
                (answer! config check)))
    (is (match? {:click? false :reason :ask-again :changed [:total]}
                (answer! config (assoc check :current-order (assoc order :total 210M)))))
    (is (match? {:approval {:status :expired} :click? false}
                (answer! config (assoc check :approval late-approval))))))

(def ^:private final-click-check
  {:command :approval-check :approved-order kettle-order :current-order kettle-order :page-url review-page
   :approval {:asked-at "2026-12-26T11:50:00-03:00" :answer :yes :answered-at "2026-12-26T11:55:00-03:00"}})

(deftest the-final-click-happens-only-on-an-allowlisted-review-page-of-the-approved-site
  (let [config (install! (assoc local-settings :site-allowlist ["shop.example" "other.example"]))]
    (doseq [[page-url reason] [[nil :site-not-allowed] ["http://www.shop.example/checkout" :site-not-allowed]
                               ["https://www.shop.example:8443/checkout" :site-not-allowed]
                               ["https://shop.example.evil.invalid/checkout" :site-not-allowed]
                               ["https://www.other.example/checkout" :site-not-approved]]]
      (testing (pr-str page-url)
        (is (match? {:click? false :reason reason :approval {:status :approved}}
                    (answer! config (assoc final-click-check :page-url page-url))))))
    (is (match? {:click? false :reason :site-not-approved}
                (answer! config (assoc final-click-check :approved-order (assoc kettle-order :site "evil.invalid")
                                       :current-order (assoc kettle-order :site "evil.invalid")))))
    (is (match? {:click? true} (answer! config (assoc final-click-check :page-url "https://SHOP.EXAMPLE./checkout"))))))

(deftest the-final-click-needs-a-valid-certificate-on-the-review-page
  (let [hosts (atom [])
        expired {:certificate-check! (fn [{:keys [host]}] (swap! hosts conj host) {:certificate :expired :host host})}]
    (is (match? {:click? false :reason :bad-certificate :certificate :expired :approval {:status :approved}}
                (answer! (install!) final-click-check expired)))
    (is (= ["www.shop.example"] @hosts))))

(defn- clock-crossing-the-deadline
  "A clock inside the approval window on its first reading and past the deadline afterwards."
  []
  (let [readings (atom ["2026-12-26T12:00:00-03:00" "2026-12-26T12:20:01-03:00"])]
    (fn [_]
      (let [[now & later] @readings]
        (when (seq later) (reset! readings later))
        now))))

(deftest an-approval-that-expires-during-the-certificate-check-allows-no-click
  (is (match? {:click? false :approval {:status :expired}}
              (answer! (install!) final-click-check {:now! (clock-crossing-the-deadline)}))))

(deftest a-card-code-fill-whose-approval-expires-during-the-certificate-check-fills-nothing
  (let [requests (atom [])]
    (answer! (install! card-code-settings) card-code-fill
             {:now! (clock-crossing-the-deadline) :fill-card-code! #(swap! requests conj %)})
    (is (= [] @requests))))

(deftest the-certificate-is-checked-only-for-a-click-that-is-otherwise-allowed
  (let [hosts (atom [])
        expired {:certificate-check! (fn [{:keys [host]}] (swap! hosts conj host) {:certificate :expired :host host})}]
    (is (match? {:click? false :reason :ask-again}
                (answer! (install!) (assoc final-click-check :current-order (assoc kettle-order :total 210M)) expired)))
    (is (= [] @hosts))))

(deftest the-reply-window-comes-from-config
  (is (match? {:approval {:status :waiting :minutes-left 5}}
              (answer! (install! (assoc local-settings :waiting-time-user-reply 15))
                       {:command :approval-check :approval {:asked-at "2026-12-26T11:50:00-03:00"}
                        :approved-order {} :current-order {}}))))

(deftest recorded-purchases-count-towards-the-monthly-cap
  (let [config (install!)]
    (testing "a first purchase fits"
      (is (match? {:verdict :within-cap :spent 0.00M}
                  (answer! config {:command :monthly-spend :card-ending "0000" :amount 200 :currency "BRL"}))))
    (testing "it is recorded"
      (is (match? {:recorded? true :entries 1}
                  (answer! config {:command :record-purchase :purchase-id "order-1" :card-ending "0000" :amount 200
                                   :currency "BRL" :site "shop.example"}))))
    (testing "the next one would pass the cap"
      (is (match? {:verdict :over-cap :spent 200.00M :over-by 50.00M}
                  (answer! config {:command :monthly-spend :card-ending "0000" :amount 150 :currency "BRL"}))))))

(deftest a-card-that-is-not-configured-has-no-cap-check
  (is (match? {:status :not-configured}
              (answer! (install!) {:command :monthly-spend :card-ending "9999" :amount 1 :currency "BRL"}))))

(deftest a-purchase-is-recorded-at-the-current-time-only
  (let [config (install!)
        purchase {:command :record-purchase :purchase-id "order-1" :card-ending "0000" :amount 200 :currency "BRL"
                  :site "shop.example"}]
    (is (= {:error :unsupported-option :option :at}
           (answer! config (assoc purchase :at "2026-11-01T12:00:00-03:00"))))
    (is (not (.exists (io/file *workspace* "private/ledger.edn"))))
    (answer! config purchase)
    (is (match? [{:at "2026-12-26T12:00:00-03:00" :kind :purchase :purchase-id "order-1"}]
                (edn/read-string (slurp (str *workspace* "/private/ledger.edn")))))))

(deftest a-purchase-needs-a-purchase-id
  (let [config (install!)
        purchase {:command :record-purchase :card-ending "0000" :amount 200 :currency "BRL" :site "shop.example"}]
    (doseq [purchase-id [nil "" (apply str (repeat 129 "x"))]]
      (is (= {:error :invalid-purchase-id :field :purchase-id}
             (answer! config (assoc purchase :purchase-id purchase-id)))))
    (is (not (.exists (io/file *workspace* "private/ledger.edn"))))))

(deftest a-retried-purchase-is-recorded-once-and-a-reused-id-is-a-conflict
  (let [config (install!)
        purchase {:command :record-purchase :purchase-id "order-1" :card-ending "0000" :amount 200 :currency "BRL"
                  :site "shop.example"}
        ledger (io/file *workspace* "private/ledger.edn")]
    (is (= {:recorded? true :entries 1} (answer! config purchase)))
    (let [recorded (slurp ledger)]
      (is (= {:recorded? true :already-recorded? true} (answer! config purchase)))
      (is (= {:error :purchase-id-conflict} (answer! config (assoc purchase :amount 250))))
      (is (= recorded (slurp ledger))))))

(defn- reservation
  "A reserve-budget command for card 0000 in BRL on shop.example."
  [purchase-id amount]
  {:command :reserve-budget :purchase-id purchase-id :card-ending "0000" :amount amount :currency "BRL"
   :site "shop.example"})

(deftest two-reservations-at-once-never-pass-the-cap-together
  (let [config (install!)
        verdicts (->> ["order-1" "order-2"]
                      (mapv #(future (answer! config (reservation % 200))))
                      (map (comp :verdict deref)))]
    (is (= [:over-cap :reserved] (sort verdicts)))
    (is (match? [{:kind :reservation :amount 200.00M}]
                (edn/read-string (slurp (str *workspace* "/private/ledger.edn")))))))

(defn- holding-the-ledger-lock!
  "Hold the workspace ledger's lock from another channel while work runs; return what work returns."
  [work]
  (let [lock-file (io/file *workspace* "private/ledger.edn.lock")]
    (.mkdirs (.getParentFile lock-file))
    (with-open [channel (FileChannel/open (.toPath lock-file)
                                          (into-array OpenOption [StandardOpenOption/CREATE StandardOpenOption/WRITE]))
                _ (.lock channel)]
      (work))))

(deftest the-time-of-a-reservation-or-purchase-is-read-once-the-ledger-lock-is-held
  (doseq [command [:reserve-budget :record-purchase]]
    (testing command
      (let [config (install!)
            sampled (promise)
            released (atom nil)
            clock {:now! (fn [_] (deliver sampled (System/nanoTime)) "2026-12-26T12:00:00-03:00")}
            run (holding-the-ledger-lock!
                 (fn []
                   (let [run (future (answer! config (assoc (reservation (name command) 10) :command command) clock))]
                     (Thread/sleep 300)
                     (reset! released (System/nanoTime))
                     run)))]
        (is (match? {:error m/absent} @run))
        (is (<= @released (deref sampled 10000 Long/MIN_VALUE)) "the clock was read before the lock, or never")))))

(deftest a-reservation-over-the-cap-writes-nothing
  (let [config (install!)]
    (is (match? {:verdict :over-cap :spent 0.00M :reserved 0.00M :over-by 1.00M}
                (answer! config (reservation "order-1" 301))))
    (is (not (.exists (io/file *workspace* "private/ledger.edn"))))))

(deftest a-reserved-order-becomes-a-purchase-when-it-is-recorded
  (let [config (install!)]
    (is (match? {:verdict :reserved :purchase-id "order-1" :remaining-after 100.00M}
                (answer! config (reservation "order-1" 200))))
    (is (match? {:verdict :over-cap :spent 0.00M :reserved 200.00M}
                (answer! config {:command :monthly-spend :card-ending "0000" :amount 150 :currency "BRL"})))
    (is (= {:recorded? true :entries 1}
           (answer! config (assoc (reservation "order-1" 200) :command :record-purchase))))
    (is (match? {:verdict :within-cap :spent 200.00M :reserved 0.00M}
                (answer! config {:command :monthly-spend :card-ending "0000" :amount 100 :currency "BRL"})))))

(deftest a-released-reservation-frees-the-budget
  (let [config (install!)]
    (answer! config (reservation "order-1" 200))
    (is (= {:released? true :purchase-id "order-1"}
           (answer! config {:command :release-budget :purchase-id "order-1"})))
    (is (match? {:verdict :within-cap :reserved 0.00M}
                (answer! config {:command :monthly-spend :card-ending "0000" :amount 300 :currency "BRL"})))
    (is (= {:released? false :reason :not-reserved}
           (answer! config {:command :release-budget :purchase-id "order-1"})))))

(deftest a-ledger-where-two-lines-share-a-purchase-id-is-never-changed
  (let [config (install!)
        file (io/file *workspace* "private/ledger.edn")
        reserved {:kind :reservation :purchase-id "order-1" :at "2026-12-26T11:00:00-03:00" :card-ending "0000"
                  :amount 200.00M :currency "BRL" :site "shop.example"}
        text (pr-str [reserved (assoc reserved :kind :purchase)])]
    (.mkdirs (.getParentFile file))
    (spit file text)
    (is (= {:error :invalid-ledger} (answer! config {:command :release-budget :purchase-id "order-1"})))
    (is (= {:error :invalid-ledger} (answer! config (assoc (reservation "order-1" 200) :command :record-purchase))))
    (is (= {:error :invalid-ledger} (answer! config (reservation "order-2" 10))))
    (is (= text (slurp file)))))

(deftest a-ledger-lock-the-user-may-not-open-is-named-never-an-internal-error
  (let [config (install!)
        lock-file (io/file *workspace* "private/ledger.edn.lock")]
    (answer! config (reservation "order-1" 10))
    (Files/setPosixFilePermissions (.toPath lock-file) (PosixFilePermissions/fromString "---------"))
    (try
      (doseq [request [(reservation "order-2" 10)
                       {:command :record-purchase :purchase-id "order-3" :card-ending "0000" :amount 10
                        :currency "BRL" :site "shop.example"}
                       {:command :release-budget :purchase-id "order-1"}]]
        (testing (:command request)
          (is (= {:error :ledger-access-denied} (answer! config request)))))
      (is (match? {:verdict :within-cap :reserved 10.00M}
                  (answer! config {:command :monthly-spend :card-ending "0000" :amount 10 :currency "BRL"})))
      (finally (Files/setPosixFilePermissions (.toPath lock-file) (PosixFilePermissions/fromString "rw-------"))))))

(deftest a-ledger-folder-the-user-may-not-open-stops-every-ledger-command
  (let [config (install!)
        folder (io/file *workspace* "private")
        purchase {:command :record-purchase :purchase-id "order-1" :card-ending "0000" :amount 250
                  :currency "BRL" :site "shop.example"}]
    (is (match? {:recorded? true} (answer! config purchase)))
    (Files/setPosixFilePermissions (.toPath folder) (PosixFilePermissions/fromString "---------"))
    (try
      (doseq [request [{:command :monthly-spend :card-ending "0000" :amount 100 :currency "BRL"}
                       (reservation "order-2" 10)
                       (assoc purchase :purchase-id "order-3")
                       {:command :release-budget :purchase-id "order-2"}]]
        (testing (:command request)
          (is (= {:error :ledger-access-denied} (answer! config request)))))
      (finally (Files/setPosixFilePermissions (.toPath folder) (PosixFilePermissions/fromString "rwx------"))))
    (is (match? {:verdict :over-cap :spent 250.00M}
                (answer! config {:command :monthly-spend :card-ending "0000" :amount 100 :currency "BRL"})))))

(deftest a-reservation-older-than-the-configured-hours-stops-counting
  (let [config (install! (assoc local-settings :reservation-hours 1))
        later {:now! (constantly "2026-12-26T13:00:01-03:00")}]
    (answer! config (reservation "order-1" 200))
    (is (match? {:verdict :within-cap :reserved 0.00M :stale-reservations ["order-1"]}
                (answer! config {:command :monthly-spend :card-ending "0000" :amount 300 :currency "BRL"} later)))
    (is (match? {:verdict :reserved}
                (answer! config (reservation "order-2" 300) later)))))

(deftest a-retried-reservation-after-its-hold-went-stale-is-renewed-at-the-current-time
  (let [config (install! (assoc local-settings :reservation-hours 1))
        later {:now! (constantly "2026-12-26T13:00:01-03:00")}]
    (answer! config (reservation "order-1" 200))
    (is (match? {:verdict :reserved :renewed? true :reserved 0.00M}
                (answer! config (reservation "order-1" 200) later)))
    (is (match? [{:purchase-id "order-1" :at "2026-12-26T13:00:01-03:00"}]
                (edn/read-string (slurp (str *workspace* "/private/ledger.edn")))))))

(deftest a-retried-live-reservation-is-renewed-so-a-fresh-approval-window-stays-covered
  (let [config (install! (assoc local-settings :reservation-hours 1))
        retried {:now! (constantly "2026-12-26T12:40:00-03:00")}]
    (is (match? {:verdict :reserved :expires-at "2026-12-26T13:00:00-03:00"}
                (answer! config (reservation "order-1" 200))))
    (is (match? {:verdict :reserved :already-reserved? true :expires-at "2026-12-26T13:40:00-03:00"}
                (answer! config (reservation "order-1" 200) retried)))
    (is (match? [{:purchase-id "order-1" :at "2026-12-26T12:40:00-03:00"}]
                (edn/read-string (slurp (str *workspace* "/private/ledger.edn")))))
    (is (match? {:verdict :over-cap :reserved 200.00M :stale-reservations []}
                (answer! config {:command :monthly-spend :card-ending "0000" :amount 150 :currency "BRL"}
                         {:now! (constantly "2026-12-26T13:30:00-03:00")})))))

(deftest a-reservation-needs-a-card-choice
  (is (match? {:status :ask-user}
              (answer! (install!) (dissoc (reservation "order-1" 10) :card-ending)))))

(deftest budget-and-purchases-are-recorded-only-for-allowlisted-sites
  (let [config (install!)]
    (doseq [command [:reserve-budget :record-purchase]
            site ["other.example" "shop.example.evil.invalid" "" nil 42]]
      (testing (pr-str command site)
        (is (= {:error :not-on-allowlist :field :site}
               (answer! config (assoc (reservation "order-1" 10) :command command :site site))))))
    (is (not (.exists (io/file *workspace* "private"))))
    (is (match? {:verdict :reserved} (answer! config (assoc (reservation "order-1" 10) :site "www.shop.example"))))
    (is (match? {:recorded? true}
                (answer! config (assoc (reservation "order-2" 10) :command :record-purchase :site "SHOP.EXAMPLE"))))))

(deftest a-cap-check-needs-a-positive-amount
  (doseq [amount [0 -5 "200"]]
    (testing (pr-str amount)
      (is (= {:error :invalid-amount :field :amount}
             (answer! (install!) {:command :monthly-spend :card-ending "0000" :amount amount :currency "BRL"}))))))

(deftest a-currency-is-trimmed-and-capitalised-and-refused-only-when-not-three-letters
  (let [config (install!)]
    (is (match? {:verdict :within-cap}
                (answer! config {:command :monthly-spend :card-ending "0000" :amount 10 :currency " brl"})))
    (is (match? {:verdict :within-max :currency "BRL"}
                (answer! config {:command :price-total :offer {:card-price 10 :currency "brl "}
                                 :max-total 300 :max-currency "Brl"})))
    (doseq [currency ["BR" "BRLL" "R$"]]
      (testing (pr-str currency)
        (is (= {:error :invalid-currency :field :currency}
               (answer! config {:command :monthly-spend :card-ending "0000" :amount 10 :currency currency})))
        (is (= {:error :invalid-currency :field :currency}
               (answer! config (assoc (reservation "order-1" 10) :currency currency))))
        (is (= {:error :invalid-currency :field :max-currency}
               (answer! config {:command :price-total :offer {:card-price 10 :currency "BRL"}
                                :max-total 300 :max-currency currency})))))
    (is (not (.exists (io/file *workspace* "private/ledger.edn"))))
    (is (match? {:verdict :reserved} (answer! config (assoc (reservation "order-1" 10) :currency "brl"))))
    (is (match? [{:currency "BRL"}] (edn/read-string (slurp (io/file *workspace* "private/ledger.edn")))))))

(deftest a-purchase-finer-than-cents-is-refused-and-the-ledger-stays-readable
  (let [config (install!)
        purchase {:command :record-purchase :purchase-id "order-1" :card-ending "0000" :currency "BRL"
                  :site "shop.example"}]
    (is (= {:error :invalid-amount :field :amount} (answer! config (assoc purchase :amount 0.001M))))
    (is (match? {:recorded? true :entries 1} (answer! config (assoc purchase :amount 10))))
    (is (match? {:verdict :within-cap :spent 10.00M}
                (answer! config {:command :monthly-spend :card-ending "0000" :amount 1 :currency "BRL"})))))

(deftest an-amount-too-long-once-written-in-cents-never-reaches-the-ledger
  (let [config (install!)
        file (io/file *workspace* "private/ledger.edn")
        purchase {:command :record-purchase :card-ending "1111" :currency "BRL" :site "shop.example"}
        reserve {:command :reserve-budget :card-ending "1111" :currency "BRL" :site "shop.example"}
        spent #(:spent (answer! config {:command :monthly-spend :card-ending "1111" :amount 1 :currency "BRL"}))]
    (answer! config (assoc purchase :purchase-id "order-0" :amount 10))
    (doseq [[label amount] [["float 1.0E28" 1.0E28] ["29-digit integer" (bigint 1e28)]]]
      (testing label
        (let [before (slurp file)]
          (is (= {:error :invalid-amount :field :amount}
                 (answer! config (assoc purchase :purchase-id "order-1" :amount amount))))
          (is (= {:error :invalid-amount :field :amount}
                 (answer! config (assoc reserve :purchase-id "order-2" :amount amount))))
          (is (= before (slurp file))))))
    (is (match? {:recorded? true} (answer! config (assoc purchase :purchase-id "order-3" :amount 1.0E27))))
    (is (match? {:verdict :reserved}
                (answer! config (assoc reserve :purchase-id "order-4" :amount (bigint 1e27)))))
    (is (== (+ 10M 1E27M) (spent)))
    (is (== 1E27M (:reserved (answer! config {:command :monthly-spend :card-ending "1111" :amount 1
                                              :currency "BRL"}))))))

(deftest bank-charges-are-read-against-the-order
  (let [charge {:status "settled" :amount "199.90" :at "2026-12-26T15:01:00Z"}]
    (is (match? {:verdict :possible-double-charge}
                (answer! (install!) {:command :settlement-check
                                     :order {:total "199.90" :placed-at "2026-12-26T12:00:00-03:00"}
                                     :charges [(assoc charge :id "a") (assoc charge :id "b")]})))))

(deftest an-order-total-that-is-not-a-positive-amount-is-refused-by-name
  (is (= {:error :invalid-amount :field :total}
         (answer! (install!) {:command :settlement-check
                              :order {:total "-199.90" :placed-at "2026-12-26T12:00:00-03:00"} :charges []}))))

(deftest float-order-totals-and-charge-amounts-are-read-by-their-plain-value
  (let [order {:placed-at "2026-12-26T12:00:00Z" :currency "BRL" :merchant "Example Store"}
        charge {:id "charge-a" :status "settled" :at "2026-12-26T12:01:00Z" :currency "BRL" :title "EXAMPLE STORE"}]
    (doseq [[total paid] [[1.0E8 100000000M] [100000000M 1.0E8] [1.0E-6 0.000001M] [0.000001M 1.0E-6]]]
      (testing (pr-str total paid)
        (is (= {:verdict :settled :charge-ids ["charge-a"]}
               (answer! (install!) {:command :settlement-check :order (assoc order :total total)
                                    :charges [(assoc charge :amount paid)]})))))
    (is (= {:error :invalid-amount :field :total}
           (answer! (install!) {:command :settlement-check :order (assoc order :total 1.0E30) :charges []})))))

(deftest the-card-code-fill-hands-proton-pass-only-the-configured-request
  (let [requests (atom [])
        fill! (fn [request]
                (swap! requests conj request)
                {:filled :card-code :card-ending "0000"})
        printed (with-out-str (cli/answer! (install! card-code-settings) card-code-fill
                                           (assoc quiet-effects :fill-card-code! fill!)))]
    (is (match? [{:vault "Example Vault" :item "Example Card" :card-ending "0000"
                  :page-origin ["https://www.shop.example"] :field-origin "https://fields.example"
                  :selector "#securityCode" :purpose "Pay order 1"}]
                @requests))
    (is (= {:filled :card-code :card-ending "0000"} (edn/read-string printed)))))

(deftest a-card-code-fill-without-an-allowed-final-click-never-reaches-proton-pass
  (let [requests (atom [])
        fill-effects {:fill-card-code! #(swap! requests conj %)}
        config (install! card-code-settings)]
    (testing "the order changed since the approval"
      (is (match? {:status :refused :reason :not-approved
                   :click-verdict {:click? false :reason :ask-again :changed [:total]}}
                  (answer! config (assoc card-code-fill :current-order (assoc kettle-order :total 250M))
                           fill-effects))))
    (testing "the approval expired"
      (is (match? {:status :refused :reason :not-approved :click-verdict {:approval {:status :expired}}}
                  (answer! config (assoc-in card-code-fill [:approval :asked-at] "2026-12-26T11:00:00-03:00")
                           fill-effects))))
    (testing "the approved order was paid with another card"
      (is (match? {:status :refused :reason :card-not-approved}
                  (answer! config (assoc card-code-fill :approved-order (assoc kettle-order :card-ending "1111")
                                         :current-order (assoc kettle-order :card-ending "1111"))
                           fill-effects))))
    (is (= [] @requests))))

(deftest a-card-code-fill-on-a-page-the-final-click-check-refuses-never-reaches-proton-pass
  (let [requests (atom [])
        fill-effects {:fill-card-code! #(swap! requests conj %)}
        config (install! card-code-settings)]
    (doseq [[page-url reason] [[nil :site-not-allowed] ["https://evil.invalid/checkout" :site-not-allowed]]]
      (testing (pr-str page-url)
        (is (match? {:status :refused :reason :not-approved :click-verdict {:click? false :reason reason}}
                    (answer! config (assoc card-code-fill :page-url page-url) fill-effects)))))
    (is (match? {:status :refused :reason :not-approved :click-verdict {:reason :bad-certificate}}
                (answer! config card-code-fill
                         (assoc fill-effects :certificate-check! (constantly {:certificate :untrusted})))))
    (is (= [] @requests))))

(deftest a-card-code-fill-that-config-does-not-allow-never-reaches-proton-pass
  (let [requests (atom [])]
    (is (match? {:status :refused :reason :card-field-not-configured}
                (answer! (install!) card-code-fill {:fill-card-code! #(swap! requests conj %)})))
    (is (= [] @requests))))

(deftest a-card-code-fill-for-another-site-than-the-approved-order-never-reaches-proton-pass
  (let [requests (atom [])
        other-order (assoc kettle-order :site "other.example")
        config (install! (update card-code-settings :site-allowlist conj "other.example"))
        fill (assoc card-code-fill :approved-order other-order :current-order other-order)
        fill-effects {:fill-card-code! #(swap! requests conj %)}]
    (testing "the review page is on the fill's site, not the approved one"
      (is (match? {:status :refused :reason :not-approved :click-verdict {:reason :site-not-approved}}
                  (answer! config fill fill-effects))))
    (testing "the review page is on the approved site, the fill on another"
      (is (match? {:status :refused :reason :site-not-approved :site "shop.example"}
                  (answer! config (assoc fill :page-url "https://www.other.example/checkout") fill-effects))))
    (is (= [] @requests))))

(deftest a-card-code-refusal-from-proton-pass-is-printed-as-its-reason
  (is (match? {:error :wrong-card}
              (answer! (install! card-code-settings) card-code-fill
                       {:fill-card-code! (fn [_] (throw (ex-info "The saved card does not end in the expected digits"
                                                                 {:reason :wrong-card})))}))))

(deftest a-refusal-is-printed-as-a-reason-without-the-refused-value
  (let [printed (with-out-str (cli/answer! (install!) {:command :price-total :offer {:card-price "secret-looking-text"}}
                                           quiet-effects))]
    (is (match? {:error :invalid-price :field :card-price} (edn/read-string printed)))
    (is (not (str/includes? printed "secret-looking-text")))))

(deftest an-unexpected-failure-prints-one-map-naming-only-its-type
  (doseq [[failure type-name] [[(IllegalStateException. "secret-looking-text") "IllegalStateException"]
                               [(StackOverflowError. "secret-looking-text") "StackOverflowError"]]]
    (testing type-name
      (let [printed (with-out-str (cli/answer! (install!) {:command :check-site :url "https://shop.example/p/1"}
                                               (assoc quiet-effects :certificate-check! (fn [_] (throw failure)))))]
        (is (= {:error :internal-error :type type-name} (edn/read-string printed)))
        (is (not (str/includes? printed "secret-looking-text")))))))

(deftest a-local-config-that-cannot-be-read-prints-one-map-without-its-text
  (doseq [text ["{:card-token sk-live-SECRET-TOKEN-0000/}" "{:card-token #secret-tag \"SECRET-TOKEN-0000\"}"
                "{:card-token \"SECRET-TOKEN-0000\""]]
    (testing (subs text 0 14)
      (let [config (install! nil)]
        (spit (str *workspace* "/config.local.edn") text)
        (let [printed (with-out-str (cli/answer! config {:command :check-config} quiet-effects))]
          (is (match? (m/equals {:error :invalid-config :type string?}) (edn/read-string printed)))
          (is (not (str/includes? printed "SECRET"))))))))

(deftest a-local-config-nested-too-deep-to-read-prints-one-map
  (let [config (install! nil)]
    (spit (str *workspace* "/config.local.edn") (str (apply str (repeat 200000 "[")) (apply str (repeat 200000 "]"))))
    (is (= {:error :invalid-config :type "StackOverflowError"}
           (edn/read-string (with-out-str (cli/answer! config {:command :check-config} quiet-effects)))))))

(deftest a-purpose-that-is-not-text-is-refused
  (is (match? {:status :refused :reason :missing-purpose}
              (answer! (install! card-code-settings) (assoc card-code-fill :purpose 42)
                       {:fill-card-code! (fn [_] (throw (ex-info "never reached" {:reason :reached})))}))))

(deftest an-unknown-command-is-refused
  (is (match? {:error :unknown-command} (answer! (install!) {:command :buy-everything}))))

(deftest the-command-line-refuses-injected-effects-and-config
  (doseq [[option value] [[:effects quiet-effects] [:config "/elsewhere/config.edn"]]]
    (testing option
      (is (= {:error :unsupported-option :option option}
             (edn/read-string (with-out-str (cli/main! {:command :check-config option value}))))))))

(deftest the-command-line-reads-the-skill-config-beside-it
  (is (= (with-out-str (cli/answer! "config.edn" {:command :check-config} {}))
         (with-out-str (cli/main! {:command :check-config})))))

(deftest without-overrides-the-real-clock-is-used
  (let [asked-at (str (.minusMinutes (OffsetDateTime/now) 1))]
    (is (match? {:approval {:status :waiting :minutes-left 29}}
                (edn/read-string (with-out-str (cli/answer! (install!) {:command :approval-check
                                                                        :approval {:asked-at asked-at}
                                                                        :approved-order {} :current-order {}}
                                                            {})))))))
