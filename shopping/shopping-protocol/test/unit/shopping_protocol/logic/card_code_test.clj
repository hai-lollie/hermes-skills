(ns shopping-protocol.logic.card-code-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.matchers :as m]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.logic.card-code :as card-code]))

(def ^:private card-field
  {:page-origins ["https://www.market.example"] :field-origin "https://fields.example" :selector "#securityCode"})

(def ^:private settings
  {:site-allowlist ["market.example"]
   :credit-cards [{:ending "0000" :proton-pass-item {:vault "Example Vault" :item "Example Card"}}]
   :card-fields {"market.example" card-field}})

(defn- approved-request
  "The fill request after the final click was allowed for an order on market.example paid with card 0000."
  [settings options]
  (card-code/fill-request settings (merge {:approved-order {:card-ending "0000" :site "market.example"}} options)
                          {:click? true}))

(deftest a-fill-before-the-final-click-is-allowed-is-refused
  (is (= {:status :refused :reason :not-approved :click-verdict {:click? false :reason :ask-again :changed [:total]}}
         (card-code/fill-request settings {:site "market.example" :purpose "Pay" :approved-order {:card-ending "0000"}}
                                 {:click? false :reason :ask-again :changed [:total]}))))

(deftest a-fill-for-a-card-the-user-did-not-approve-is-refused
  (is (match? {:status :refused :reason :card-not-approved :card-ending "0000"}
              (approved-request settings {:site "market.example" :purpose "Pay"
                                          :approved-order {:card-ending "1111" :site "market.example"}}))))

(deftest a-fill-on-another-site-than-the-approved-order-is-refused
  (let [two-sites (-> settings
                      (update :site-allowlist conj "other.example")
                      (assoc-in [:card-fields "other.example" :page-origins] ["https://other.example"]))]
    (doseq [approved-site ["other.example" nil "" :market.example "market.example.evil.invalid"]]
      (testing (pr-str approved-site)
        (is (match? {:status :refused :reason :site-not-approved :site "market.example"}
                    (approved-request two-sites {:site "market.example" :purpose "Pay"
                                                 :approved-order {:card-ending "0000" :site approved-site}})))))))

(deftest the-approved-site-may-be-written-as-any-host-of-the-same-allowlist-entry
  (doseq [approved-site ["MARKET.EXAMPLE." "www.market.example"]]
    (testing approved-site
      (is (match? {:status :ready}
                  (approved-request settings {:site "market.example" :purpose "Pay"
                                              :approved-order {:card-ending "0000" :site approved-site}}))))))

(deftest a-card-field-page-off-the-allowlist-is-refused
  (is (match? {:status :refused :reason :page-origin-not-allowlisted :site "market.example"}
              (approved-request (assoc-in settings [:card-fields "market.example" :page-origins]
                                          ["https://www.market.example" "http://www.market.example"])
                                {:site "market.example" :purpose "Pay"}))))

(deftest a-card-field-page-of-another-allowlisted-site-is-refused
  (is (match? {:status :refused :reason :page-origin-not-this-site :site "market.example"}
              (approved-request (-> settings
                                    (update :site-allowlist conj "other.example")
                                    (assoc-in [:card-fields "market.example" :page-origins]
                                              ["https://www.market.example" "https://www.other.example"]))
                                {:site "market.example" :purpose "Pay"}))))

(deftest a-configured-site-and-card-make-a-fill-request
  (is (match? {:status :ready
               :request (m/equals {:vault "Example Vault" :item "Example Card" :card-ending "0000"
                                   :page-origin ["https://www.market.example"] :field-origin "https://fields.example"
                                   :selector "#securityCode" :purpose "Pay order 1"})}
              (approved-request settings {:site "market.example" :purpose "Pay order 1"}))))

(deftest a-site-without-a-card-field-entry-is-refused
  (is (match? {:status :refused :reason :card-field-not-configured :site "other.example"}
              (approved-request (update settings :site-allowlist conj "other.example")
                                {:site "other.example" :purpose "Pay"}))))

(deftest a-card-field-entry-for-a-site-off-the-allowlist-is-refused
  (is (match? {:status :refused :reason :not-on-allowlist :site "market.example"}
              (approved-request (assoc settings :site-allowlist ["shop.example"])
                                {:site "market.example" :purpose "Pay"}))))

(deftest the-card-comes-from-the-card-choice
  (let [two-cards (update settings :credit-cards conj
                          {:ending "1111" :proton-pass-item {:vault "V" :item "Other Card"}})]
    (testing "several cards and none named: the user picks"
      (is (match? {:status :ask-user :card-endings ["0000" "1111"]}
                  (approved-request two-cards {:site "market.example" :purpose "Pay"}))))
    (testing "the named card is used"
      (is (match? {:status :ready :request {:item "Other Card" :card-ending "1111"}}
                  (approved-request two-cards {:site "market.example" :card-ending "1111" :purpose "Pay"
                                               :approved-order {:card-ending "1111" :site "market.example"}}))))
    (testing "an unknown ending is refused"
      (is (match? {:status :not-configured :card-ending "9999"}
                  (approved-request two-cards {:site "market.example" :card-ending "9999" :purpose "Pay"}))))))

(deftest a-card-without-a-proton-pass-item-is-refused
  (is (match? {:status :refused :reason :card-item-not-configured :card-ending "0000"}
              (approved-request (update-in settings [:credit-cards 0] dissoc :proton-pass-item)
                                {:site "market.example" :purpose "Pay"}))))

(deftest a-card-item-without-its-vault-or-its-item-name-is-refused
  (doseq [half-item [{:vault "Example Vault"} {:item "Example Card"}]]
    (testing (pr-str half-item)
      (is (match? {:status :refused :reason :card-item-not-configured :card-ending "0000"}
                  (approved-request (assoc-in settings [:credit-cards 0 :proton-pass-item] half-item)
                                    {:site "market.example" :purpose "Pay"}))))))

(deftest a-fill-without-a-purpose-is-refused
  (doseq [purpose [nil "" "  " 42 :pay]]
    (testing (pr-str purpose)
      (is (match? {:status :refused :reason :missing-purpose}
                  (approved-request settings {:site "market.example" :purpose purpose}))))))
