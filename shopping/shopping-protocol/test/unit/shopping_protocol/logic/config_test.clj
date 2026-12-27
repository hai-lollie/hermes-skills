(ns shopping-protocol.logic.config-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [matcher-combinators.matchers :as m]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.logic.config :as config]))

(defn- problems-of
  "The config problems of settings."
  [settings]
  (config/problems settings))

(def ^:private public-defaults
  {:password-systems [:proton-pass :hermes-vault]
   :site-allowlist []
   :credit-cards []
   :delivery-addresses []
   :waiting-time-user-reply 30
   :reservation-hours 24
   :ledger-file "/home/user/.hermes/local/shopping-protocol/ledger.edn"
   :timezone nil
   :seller {:min-sales 100 :min-stars 4.0 :prior-sales 1000}})

(def ^:private home
  {:label "Home" :street "Example Street" :number "1" :city "Example City" :postcode "00000-000"})

(def ^:private complete
  (assoc public-defaults
         :site-allowlist ["ebay.com" "amazon.co.jp"]
         :credit-cards [{:ending "0000" :max-spend-month 500 :max-spend-currency "BRL"}]
         :delivery-addresses [home]
         :timezone "America/Sao_Paulo"))

(deftest a-complete-config-has-no-problems
  (is (= [] (problems-of complete))))

(deftest a-fresh-install-names-every-key-the-user-must-set
  (is (match? (m/in-any-order [{:key [:site-allowlist] :problem :required}
                               {:key [:credit-cards] :problem :required}
                               {:key [:delivery-addresses] :problem :required}
                               {:key [:timezone] :problem :required}])
              (problems-of public-defaults))))

(deftest allowlist-entries-are-bare-site-names
  (doseq [entry ["https://ebay.com" "ebay.com/shop" "*.ebay.com" "" "com" "ebay..com" "ebay.com:443" 42]]
    (testing (pr-str entry)
      (is (match? [{:key [:site-allowlist 0] :problem :not-a-site-name}]
                  (problems-of (assoc complete :site-allowlist [entry])))))))

(deftest a-multi-label-entry-is-taken-as-written-so-the-user-reviews-shared-endings
  (doseq [entry ["com.br" "platform.example" "CO.JP"]]
    (testing entry
      (is (= [] (problems-of (assoc complete :site-allowlist ["ebay.com" entry])))))))

(deftest card-endings-are-four-digits
  (doseq [ending ["000" "00000" "abcd" 1234 nil]]
    (testing (pr-str ending)
      (is (match? [{:key [:credit-cards 0 :ending] :problem :not-four-digits}]
                  (problems-of (assoc-in complete [:credit-cards 0 :ending] ending)))))))

(deftest a-monthly-cap-needs-a-positive-amount-and-a-currency-code
  (is (match? [{:key [:credit-cards 0 :max-spend-month] :problem :not-a-positive-amount}]
              (problems-of (assoc-in complete [:credit-cards 0 :max-spend-month] 0))))
  (is (match? [{:key [:credit-cards 0 :max-spend-currency] :problem :not-a-currency-code}]
              (problems-of (assoc-in complete [:credit-cards 0 :max-spend-currency] "reais")))))

(deftest a-card-without-a-cap-needs-no-currency
  (is (= [] (problems-of (update-in complete [:credit-cards 0] dissoc :max-spend-month :max-spend-currency)))))

(def ^:private bank-mcp {:server "example-bank" :tools ["card_transactions" "card_bills"]})

(defn- with-bank-mcp
  "The complete config with the first card's bank MCP set to the given value."
  [value]
  (assoc-in complete [:credit-cards 0 :bank-mcp] value))

(deftest a-card-may-name-the-bank-mcp-server-and-the-tools-that-read-its-charges
  (is (= [] (problems-of (with-bank-mcp bank-mcp))))
  (is (= [] (problems-of (with-bank-mcp (assoc bank-mcp :server (apply str "A0_.-" (repeat 59 "a")))))))
  (is (= [] (problems-of (with-bank-mcp nil)))))

(deftest a-bank-mcp-server-is-a-short-mcp-name
  (doseq [server [nil "" " " "bank server" "bank/server" (apply str (repeat 65 "a")) :example-bank 42]]
    (testing (pr-str server)
      (is (= [{:key [:credit-cards 0 :bank-mcp :server] :problem :not-an-mcp-name}]
             (problems-of (with-bank-mcp (assoc bank-mcp :server server))))))))

(deftest bank-mcp-tools-are-a-non-empty-vector-of-distinct-mcp-names
  (doseq [[tools problems] [[[] [{:key [:credit-cards 0 :bank-mcp :tools] :problem :not-a-tool-list}]]
                            [nil [{:key [:credit-cards 0 :bank-mcp :tools] :problem :not-a-tool-list}]]
                            ["card_bills" [{:key [:credit-cards 0 :bank-mcp :tools] :problem :not-a-tool-list}]]
                            ['("card_bills") [{:key [:credit-cards 0 :bank-mcp :tools] :problem :not-a-tool-list}]]
                            [["card_bills" "card bills" "ok" 42]
                             [{:key [:credit-cards 0 :bank-mcp :tools 1] :problem :not-an-mcp-name}
                              {:key [:credit-cards 0 :bank-mcp :tools 3] :problem :not-an-mcp-name}]]
                            [["card_bills" "card_transactions" "card_bills"]
                             [{:key [:credit-cards 0 :bank-mcp :tools] :problem :duplicate-tools}]]]]
    (testing (pr-str tools)
      (is (= problems (problems-of (with-bank-mcp (assoc bank-mcp :tools tools))))))))

(deftest a-bank-mcp-is-a-map-of-a-server-and-tools-only
  (doseq [[value problem] [["example-bank" :not-a-map] [["example-bank"] :not-a-map]
                           ['(:server "example-bank" :tools) :not-a-map]
                           ['(:server "example-bank" :tools ["card_bills"]) :not-a-map]
                           [(assoc bank-mcp :token "private-token") :unknown-keys]]]
    (testing (pr-str problem)
      (let [problems (problems-of (with-bank-mcp value))]
        (is (= [{:key [:credit-cards 0 :bank-mcp] :problem problem}] problems))
        (is (not (re-find #"private" (pr-str problems))))))))

(deftest a-card-bank-problem-names-the-card-by-position
  (is (= [{:key [:credit-cards 1 :bank-mcp :server] :problem :not-an-mcp-name}]
         (problems-of (update complete :credit-cards conj {:ending "1111" :bank-mcp (assoc bank-mcp :server "")})))))

(deftest the-old-bank-flag-must-be-replaced-by-a-bank-mcp
  (doseq [flag [true false]]
    (is (= [{:key [:credit-cards 0 :bank-use-mcp] :problem :replaced-by-bank-mcp}]
           (problems-of (assoc-in complete [:credit-cards 0 :bank-use-mcp] flag))))))

(deftest two-cards-with-the-same-ending-are-ambiguous
  (is (match? [{:key [:credit-cards] :problem :duplicate-endings}]
              (problems-of (update complete :credit-cards conj {:ending "0000"})))))

(deftest an-address-needs-a-label-street-number-city-and-postcode
  (doseq [k [:label :street :number :city :postcode]]
    (testing k
      (is (= [{:key [:delivery-addresses 0 k] :problem :required}]
             (problems-of (update-in complete [:delivery-addresses 0] dissoc k)))))))

(deftest an-address-may-name-its-complement-neighbourhood-state-and-country
  (is (= [] (problems-of (update-in complete [:delivery-addresses 0] merge
                                    {:complement "Apt 2" :neighbourhood "Example District" :state "EX"
                                     :country "Exampleland" :number "s/n"})))))

(deftest an-address-field-without-a-letter-or-digit-is-named-never-repeated
  (doseq [[k value] [[:street "  "] [:number nil] [:complement ""] [:state 42] [:country "---"] [:label ""]
                     [:postcode ["00000"]]]]
    (testing (pr-str k value)
      (is (= [{:key [:delivery-addresses 0 k] :problem :not-text}]
             (problems-of (assoc-in complete [:delivery-addresses 0 k] value)))))))

(deftest an-address-field-of-only-signs-is-not-text-though-hash-is-a-unit-abbreviation
  (doseq [k [:street :number :complement :city :postcode :label]
          value ["#" " # " "##" "#-#"]]
    (testing (pr-str k value)
      (is (= [{:key [:delivery-addresses 0 k] :problem :not-text}]
             (problems-of (assoc-in complete [:delivery-addresses 0 k] value))))))
  (is (= [] (problems-of (assoc-in complete [:delivery-addresses 0 :complement] "#4"))))
  (is (= [] (problems-of (assoc complete :address-words {:words {"apartment" ["apt" "#"]}})))))

(deftest an-address-still-written-as-one-text-must-be-split-into-fields
  (let [problems (problems-of (assoc complete :delivery-addresses
                                     [{:label "Home" :matches "Private Street 1, Private City, 00000-000"}]))]
    (is (match? (m/embeds [{:key [:delivery-addresses 0 :matches] :problem :replaced-by-fields}
                           {:key [:delivery-addresses 0 :street] :problem :required}])
                problems))
    (is (not (re-find #"Private" (pr-str problems))))))

(deftest an-address-with-an-unknown-key-is-named-by-position
  (is (= [{:key [:delivery-addresses 0] :problem :unknown-keys}]
         (problems-of (assoc-in complete [:delivery-addresses 0 :door-code] "1234")))))

(deftest several-addresses-need-distinct-labels
  (is (match? [{:key [:delivery-addresses] :problem :duplicate-labels}]
              (problems-of (update complete :delivery-addresses conj (assoc home :label "home")))))
  (is (= [{:key [:delivery-addresses 1 :label] :problem :not-text}]
         (problems-of (update complete :delivery-addresses conj (assoc home :label 42))))))

(def ^:private address-words
  {:words {"rua" ["r"] "avenue" ["ave" "av"]}
   :states {:brazil {"sao paulo" ["sp"]} :united-states {"california" ["ca"]}}
   :countries {"brazil" ["brasil"]}})

(deftest address-words-are-maps-of-full-words-to-their-abbreviations
  (is (= [] (problems-of (assoc complete :address-words address-words))))
  (is (= [] (problems-of (assoc complete :address-words {:words {} :states {} :countries {}}))))
  (is (= [] (problems-of (dissoc complete :address-words)))))

(deftest malformed-address-words-are-named-by-position-never-repeated
  (doseq [[changed problems] [["rua" [{:key [:address-words] :problem :not-a-map}]]
                              [(assoc address-words :private {}) [{:key [:address-words] :problem :unknown-keys}]]
                              [(assoc address-words :words ["rua"])
                               [{:key [:address-words :words] :problem :not-a-map}]]
                              [(assoc-in address-words [:words "avenue"] "ave")
                               [{:key [:address-words :words 1] :problem :not-a-word-set}]]
                              [(assoc-in address-words [:words "avenue"] ["ave" ""])
                               [{:key [:address-words :words 1] :problem :not-a-word-set}]]
                              [(assoc-in address-words [:words "---"] ["private"])
                               [{:key [:address-words :words 2] :problem :not-a-word-set}]]
                              [(assoc address-words :states ["sp"])
                               [{:key [:address-words :states] :problem :not-a-map}]]
                              [(assoc-in address-words [:states :united-states] ["ca"])
                               [{:key [:address-words :states 1] :problem :not-a-map}]]
                              [(assoc-in address-words [:states :united-states "california"] [42])
                               [{:key [:address-words :states 1 0] :problem :not-a-word-set}]]
                              [(assoc-in address-words [:countries "brazil"] nil)
                               [{:key [:address-words :countries 0] :problem :not-a-word-set}]]]]
    (testing (pr-str problems)
      (let [found (problems-of (assoc complete :address-words changed))]
        (is (= problems found))
        (is (not (re-find #"private" (pr-str found))))))))

(deftest address-words-or-its-parts-that-are-not-maps-are-named-before-being-read
  (doseq [value ["words" '(words) '(:words {}) '(:words {} :states {} :countries {}) [:words {}] 42]]
    (testing (pr-str value)
      (is (= [{:key [:address-words] :problem :not-a-map}] (problems-of (assoc complete :address-words value))))))
  (doseq [k [:words :states :countries]
          value ['("rua" ["r"]) '("rua") ["rua" ["r"]] "rua"]]
    (testing (pr-str k value)
      (is (= [{:key [:address-words k] :problem :not-a-map}]
             (problems-of (assoc-in complete [:address-words k] value))))))
  (doseq [value ['("sao paulo" ["sp"]) ["sao paulo" ["sp"]]]]
    (testing (pr-str value)
      (is (= [{:key [:address-words :states 0] :problem :not-a-map}]
             (problems-of (assoc complete :address-words {:states {:brazil value}})))))))

(deftest nil-address-words-or-a-nil-part-are-named-never-silently-dropped
  (is (= [{:key [:address-words] :problem :not-a-map}] (problems-of (assoc complete :address-words nil))))
  (doseq [k [:words :states :countries]]
    (testing k
      (is (= [{:key [:address-words k] :problem :not-a-map}]
             (problems-of (assoc complete :address-words {k nil}))))))
  (is (= [{:key [:address-words :states 0] :problem :not-a-map}]
         (problems-of (assoc complete :address-words {:states {:brazil nil}}))))
  (is (= [{:key [:address-words :words 0] :problem :not-a-word-set}]
         (problems-of (assoc complete :address-words {:words {"rua" nil}})))))

(deftest a-state-list-named-by-anything-but-a-keyword-or-text-is-refused-by-position
  (doseq [country-key [42 nil ["brazil"] {:country "brazil"}]]
    (testing (pr-str country-key)
      (is (= [{:key [:address-words :states 1] :problem :not-a-country-name}]
             (problems-of (assoc complete :address-words {:states {:brazil {"sao paulo" ["sp"]}
                                                                   country-key {"example province" ["xp"]}}}))))))
  (is (= [] (problems-of (assoc complete :address-words {:states {:brazil {"sao paulo" ["sp"]}
                                                                  "exampleland" {"example province" ["xp"]}}})))))

(deftest an-abbreviation-that-is-another-full-word-is-refused-by-position
  (doseq [[words problem-key] [[{:words {"rua" ["r" "Avenida"] "avenida" ["av"]}} [:address-words :words 0]]
                               [{:words {"cidade exemplo" ["santos"] "santos" ["sts"]}} [:address-words :words 0]]
                               [{:words {"rua" ["r"]} :countries {"brasil" ["Rúa"]}} [:address-words :countries 0]]
                               [{:words {"rua" ["r"]} :states {:brazil {"sao paulo" ["rua"]}}}
                                [:address-words :states 0 0]]]]
    (testing (pr-str problem-key)
      (is (= [{:key problem-key :problem :another-full-word}]
             (problems-of (assoc complete :address-words words))))))
  (is (= [] (problems-of (assoc complete :address-words {:words {"rua" ["r" "Rua"] "street" ["st"] "saint" ["st"]}}))))
  (is (= [] (problems-of (assoc complete :address-words {:states {:brazil {"alagoas" ["al"]}
                                                                  :united-states {"alabama" ["al"]}}})))))

(deftest an-address-word-or-abbreviation-over-200-characters-is-too-long
  (let [long-text (apply str (repeat 201 "a"))
        at-limit (apply str (repeat 200 "a"))]
    (doseq [[words problem-key] [[{:words {long-text ["r"]}} [:address-words :words 0]]
                                 [{:words {"rua" ["r" long-text]}} [:address-words :words 0]]
                                 [{:states {:brazil {"sao paulo" [long-text]}}} [:address-words :states 0 0]]
                                 [{:countries {long-text ["x"]}} [:address-words :countries 0]]]]
      (testing (pr-str problem-key)
        (let [found (problems-of (assoc complete :address-words words))]
          (is (= [{:key problem-key :problem :too-long}] found))
          (is (not (str/includes? (pr-str found) long-text))))))
    (is (= [] (problems-of (assoc complete :address-words
                                  {:words {at-limit ["r"] "rua" [(str/replace at-limit "a" "b") "ru"]}}))))))

(deftest local-address-words-are-added-to-the-shipped-ones-never-replacing-them
  (let [shipped {:words {"rua" ["r"] "avenida" ["av"]}
                 :states {:brazil {"sao paulo" ["sp"]}}
                 :countries {"brasil" ["brazil"]}}
        merged {:words {"rua" ["ru" "r"] "avenida" ["av"] "travessa" ["tr"]}
                :states {:brazil {"sao paulo" ["sampa"]} :chile {"santiago" ["rm"]}}
                :countries {"brasil" ["br"]}}]
    (is (= {:words {"rua" ["r" "ru"] "avenida" ["av"] "travessa" ["tr"]}
            :states {:brazil {"sao paulo" ["sp" "sampa"]} :chile {"santiago" ["rm"]}}
            :countries {"brasil" ["brazil" "br"]}}
           (:address-words (config/with-shipped-address-words {:address-words merged} shipped)))))
  (doseq [malformed ["words" {:words ["rua"]} {:words {"rua" "r"}} {:words {"rua" '("ru")}} {:states ["sp"]}
                     {:states {:brazil "sp"}}]]
    (testing (pr-str malformed)
      (let [settings {:address-words malformed}
            shipped {:words {"rua" ["r"]} :states {:brazil {"sao paulo" ["sp"]}}}]
        (is (= (problems-of (merge complete settings))
               (problems-of (merge complete (config/with-shipped-address-words settings shipped))))))))
  (is (= {:timezone "UTC"} (config/with-shipped-address-words {:timezone "UTC"} {:words {"rua" ["r"]}}))))

(deftest password-systems-are-known-ones-in-order
  (is (match? [{:key [:password-systems] :problem :unknown-password-system}]
              (problems-of (assoc complete :password-systems [:proton-pass :sticky-note]))))
  (is (match? [{:key [:password-systems] :problem :required}]
              (problems-of (assoc complete :password-systems [])))))

(deftest the-reply-wait-is-a-whole-number-of-minutes-up-to-a-day
  (doseq [minutes [0 -5 "30" 2.5 1441 nil]]
    (testing (pr-str minutes)
      (is (match? [{:key [:waiting-time-user-reply] :problem :not-1-to-1440-minutes}]
                  (problems-of (assoc complete :waiting-time-user-reply minutes))))))
  (doseq [minutes [1 1440]]
    (is (= [] (problems-of (assoc complete :waiting-time-user-reply minutes))))))

(deftest a-budget-reservation-lasts-a-whole-number-of-hours-up-to-a-week
  (doseq [hours [0 -1 "24" 2.5 169 nil]]
    (testing (pr-str hours)
      (is (= [{:key [:reservation-hours] :problem :not-1-to-168-hours}]
             (problems-of (assoc complete :reservation-hours hours))))))
  (doseq [hours [1 168]]
    (is (= [] (problems-of (assoc complete :reservation-hours hours))))))

(deftest an-approval-window-longer-than-a-budget-reservation-is-refused
  (is (= [{:key [:waiting-time-user-reply] :problem :approval-outlives-reservation}]
         (problems-of (assoc complete :waiting-time-user-reply 61 :reservation-hours 1))))
  (is (= [] (problems-of (assoc complete :waiting-time-user-reply 60 :reservation-hours 1)))))

(deftest the-ledger-file-and-timezone-must-be-set
  (is (match? (m/in-any-order [{:key [:ledger-file] :problem :required}
                               {:key [:timezone] :problem :unknown-timezone}])
              (problems-of (assoc complete :ledger-file "" :timezone "Mars/Olympus")))))

(deftest seller-thresholds-are-counts-and-a-star-rating
  (doseq [[field value problem] [[:min-sales -1 :not-a-count] [:min-sales 2.5 :not-a-count]
                                 [:min-sales nil :not-a-count]
                                 [:prior-sales 0 :not-a-positive-count] [:prior-sales "1000" :not-a-positive-count]
                                 [:min-stars 5.5 :not-a-star-rating] [:min-stars -0.1 :not-a-star-rating]
                                 [:min-stars ##NaN :not-a-star-rating] [:min-stars "4" :not-a-star-rating]]]
    (testing (pr-str field value)
      (is (= [{:key [:seller field] :problem problem}]
             (problems-of (assoc-in complete [:seller field] value)))))))

(deftest seller-thresholds-at-their-limits-are-fine
  (is (= [] (problems-of (assoc complete :seller {:min-sales 0 :prior-sales 1 :min-stars 0}))))
  (is (= [] (problems-of (assoc complete :seller {:min-sales 0 :prior-sales 1 :min-stars 5})))))

(def ^:private card-field
  {:page-origins ["https://www.amazon.co.jp" "https://amazon.co.jp"] :field-origin "https://fields.example"
   :selector "#securityCode"})

(deftest a-card-field-entry-on-the-allowlist-with-its-own-pages-is-fine
  (let [ebay-field (assoc card-field :page-origins ["https://www.ebay.com" "https://ebay.com"])]
    (is (= [] (problems-of (assoc complete :card-fields {"amazon.co.jp" card-field "www.ebay.com" ebay-field}))))))

(deftest a-card-field-page-of-another-allowlisted-site-is-refused-by-position
  (doseq [[allowlist origin] [[["ebay.com" "amazon.co.jp"] "https://www.ebay.com"]
                              [["amazon.co.jp" "pay.amazon.co.jp"] "https://pay.amazon.co.jp"]]]
    (testing origin
      (is (= [{:key [:card-fields 0 :page-origins 1] :problem :page-origin-not-this-site}]
             (problems-of (assoc complete :site-allowlist allowlist
                                 :card-fields {"amazon.co.jp" (assoc card-field :page-origins
                                                                     ["https://amazon.co.jp" origin])})))))))

(deftest a-card-field-entry-for-a-site-off-the-allowlist-is-refused-by-position
  (doseq [card-site ["other.example" :amazon.co.jp]]
    (testing (pr-str card-site)
      (is (= [{:key [:card-fields 0] :problem :not-on-allowlist}]
             (problems-of (assoc complete :card-fields {card-site card-field})))))))

(deftest card-field-pages-must-pass-the-site-check
  (doseq [origin ["http://www.amazon.co.jp" "https://www.amazon.co.jp:8443" "https://evil.invalid" "not a url"]]
    (testing origin
      (is (= [{:key [:card-fields 0 :page-origins 1] :problem :page-origin-not-allowlisted}]
             (problems-of (assoc-in complete [:card-fields "amazon.co.jp"]
                                    (assoc card-field :page-origins ["https://amazon.co.jp" origin]))))))))

(deftest a-card-field-entry-needs-page-origins
  (doseq [origins [[] nil "https://www.amazon.co.jp"]]
    (testing (pr-str origins)
      (let [card-fields (array-map "ebay.com" (assoc card-field :page-origins ["https://ebay.com"])
                                   "amazon.co.jp" (assoc card-field :page-origins origins))]
        (is (= [{:key [:card-fields 1 :page-origins] :problem :required}]
               (problems-of (assoc complete :card-fields card-fields))))))))

(deftest a-card-field-origin-is-an-absolute-https-origin-named-by-position
  (doseq [origin [nil "" 42 "not a url" "fields.example" "https:fields.example" "http://fields.example"
                  "https://fields.example/" "https://fields.example/frame" "https://fields.example?frame=1"
                  "https://fields.example#frame" "https://fields.example:8443" "https://user@fields.example"]]
    (testing (pr-str origin)
      (let [card-fields (array-map "ebay.com" (assoc card-field :page-origins ["https://ebay.com"])
                                   "amazon.co.jp" (assoc card-field :field-origin origin))
            problems (problems-of (assoc complete :card-fields card-fields))]
        (is (= [{:key [:card-fields 1 :field-origin] :problem :not-an-https-origin}] problems))
        (is (not (re-find #"example" (pr-str problems))))))))

(deftest a-card-field-origin-may-name-the-default-port-in-any-case
  (doseq [origin ["https://fields.example" "HTTPS://Fields.Example" "https://fields.example:443"]]
    (testing origin
      (is (= [] (problems-of (assoc complete :card-fields
                                    {"amazon.co.jp" (assoc card-field :field-origin origin)})))))))

(deftest card-field-problems-never-repeat-the-configured-text
  (let [card-fields {"private-shop.example" card-field
                     "amazon.co.jp" (assoc card-field :page-origins ["https://private.invalid"])}
        problems (problems-of (assoc complete :card-fields card-fields))]
    (is (= 2 (count problems)))
    (is (not (re-find #"private" (pr-str problems))))))

(deftest a-monthly-cap-is-a-bounded-finite-amount
  (doseq [cap [##Inf ##NaN 1E-99999999M 1/3 "500"]]
    (testing (pr-str cap)
      (is (match? [{:key [:credit-cards 0 :max-spend-month] :problem :not-a-positive-amount}]
                  (problems-of (assoc-in complete [:credit-cards 0 :max-spend-month] cap)))))))

(defn- label
  "A site-name label of the given length."
  [length]
  (apply str (repeat length "a")))

(deftest site-names-and-their-labels-have-dns-lengths
  (doseq [entry [(str (label 64) ".com") (str/join "." [(label 63) (label 63) (label 63) (label 62)])]]
    (testing (count entry)
      (is (= [{:key [:site-allowlist 0] :problem :not-a-site-name}]
             (problems-of (assoc complete :site-allowlist [entry]))))))
  (let [longest (str/join "." [(label 63) (label 63) (label 63) (label 61)])]
    (is (= [] (problems-of (assoc complete :site-allowlist [longest]))))))

(deftest a-malformed-allowlist-entry-does-not-break-the-card-field-check
  (is (= [{:key [:site-allowlist 0] :problem :not-a-site-name}]
         (problems-of (assoc complete :site-allowlist [42 "amazon.co.jp"] :card-fields {"amazon.co.jp" card-field})))))

(deftest a-collection-of-the-wrong-shape-is-named-by-its-key
  (doseq [[k value problem] [[:password-systems :proton-pass :not-a-vector]
                             [:password-systems "proton-pass" :not-a-vector]
                             [:password-systems '(:proton-pass) :not-a-vector]
                             [:site-allowlist "ebay.com" :not-a-vector]
                             [:site-allowlist {"ebay.com" true} :not-a-vector]
                             [:credit-cards {:ending "0000"} :not-a-vector]
                             [:credit-cards "0000" :not-a-vector]
                             [:delivery-addresses home :not-a-vector]
                             [:delivery-addresses :home :not-a-vector]
                             [:card-fields [["amazon.co.jp" card-field]] :not-a-map]
                             [:card-fields "amazon.co.jp" :not-a-map]]]
    (testing (pr-str k value)
      (is (= [{:key [k] :problem problem}] (problems-of (assoc complete k value)))))))

(deftest list-entries-that-are-not-maps-are-named-by-position
  (doseq [[k value] [[:credit-cards [{:ending "0000"} "1111"]]
                     [:delivery-addresses [home ["Office"]]]]]
    (testing (pr-str k)
      (is (= [{:key [k 1] :problem :not-a-map}] (problems-of (assoc complete k value))))))
  (doseq [entry ["https://fields.example" '(:page-origins) '(:page-origins ["https://ebay.com"] :selector)]]
    (testing (pr-str entry)
      (is (= [{:key [:card-fields 1] :problem :not-a-map}]
             (problems-of (assoc complete :card-fields (array-map "amazon.co.jp" card-field "ebay.com" entry))))))))

(deftest missing-optional-card-fields-have-no-problem
  (is (= [] (problems-of (assoc complete :card-fields nil))))
  (is (= [] (problems-of (dissoc complete :card-fields)))))
