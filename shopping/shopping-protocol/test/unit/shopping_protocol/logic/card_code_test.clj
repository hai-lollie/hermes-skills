(ns shopping-protocol.logic.card-code-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.matchers :as m]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.logic.card-code :as card-code]))

(def ^:private card-field
  {:page-origins ["https://www.market.example"] :field-origin "https://fields.example" :selector "#securityCode"})

(def ^:private settings
  {:site-allowlist ["market.example"]
   :credit-cards [{:ending "0000" :bank-use-mcp false :proton-pass-item {:vault "Example Vault" :item "Example Card"}}]
   :card-fields {"market.example" card-field}})

(deftest a-configured-site-and-card-make-a-fill-request
  (is (match? {:status :ready
               :request (m/equals {:vault "Example Vault" :item "Example Card" :card-ending "0000"
                                   :page-origin ["https://www.market.example"] :field-origin "https://fields.example"
                                   :selector "#securityCode" :purpose "Pay order 1"})}
              (card-code/fill-request settings {:site "market.example" :purpose "Pay order 1"}))))

(deftest a-site-without-a-card-field-entry-is-refused
  (is (match? {:status :refused :reason :card-field-not-configured :site "other.example"}
              (card-code/fill-request (update settings :site-allowlist conj "other.example")
                                      {:site "other.example" :purpose "Pay"}))))

(deftest a-card-field-entry-for-a-site-off-the-allowlist-is-refused
  (is (match? {:status :refused :reason :not-on-allowlist :site "market.example"}
              (card-code/fill-request (assoc settings :site-allowlist ["shop.example"])
                                      {:site "market.example" :purpose "Pay"}))))

(deftest the-card-comes-from-the-card-choice
  (let [two-cards (update settings :credit-cards conj {:ending "1111" :bank-use-mcp true
                                                        :proton-pass-item {:vault "V" :item "Other Card"}})]
    (testing "several cards and none named: the user picks"
      (is (match? {:status :ask-user :card-endings ["0000" "1111"]}
                  (card-code/fill-request two-cards {:site "market.example" :purpose "Pay"}))))
    (testing "the named card is used"
      (is (match? {:status :ready :request {:item "Other Card" :card-ending "1111"}}
                  (card-code/fill-request two-cards {:site "market.example" :card-ending "1111" :purpose "Pay"}))))
    (testing "an unknown ending is refused"
      (is (match? {:status :not-configured :card-ending "9999"}
                  (card-code/fill-request two-cards {:site "market.example" :card-ending "9999" :purpose "Pay"}))))))

(deftest a-card-without-a-proton-pass-item-is-refused
  (is (match? {:status :refused :reason :card-item-not-configured :card-ending "0000"}
              (card-code/fill-request (update-in settings [:credit-cards 0] dissoc :proton-pass-item)
                                      {:site "market.example" :purpose "Pay"}))))

(deftest a-fill-without-a-purpose-is-refused
  (doseq [purpose [nil "" "  "]]
    (testing (pr-str purpose)
      (is (match? {:status :refused :reason :missing-purpose}
                  (card-code/fill-request settings {:site "market.example" :purpose purpose}))))))
