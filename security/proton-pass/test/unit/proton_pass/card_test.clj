(ns proton-pass.card-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test :refer [match?]]
            [proton-pass.logic.card :as card]))

(defn- card-view
  "Build pass-cli's JSON view of a card item with the given card fields."
  [credit-card]
  {"item" {"content" {"title" "Example Card" "content" {"CreditCard" credit-card}}}})

(deftest a-saved-card-keeps-only-its-ending-and-security-code-test
  (testing "the card number is reduced to its last four digits, whatever its spacing"
    (is (= {:ending "1111" :security-code "123"}
           (card/saved-card (card-view {"cardholder_name" "Example Holder" "number" "4111 1111 1111 1111"
                                        "verification_number" "123" "expiration_date" "2030-01" "pin" ""})))))
  (testing "an item that is not a card, or a number shorter than four digits, has no ending"
    (is (= {:ending nil :security-code nil}
           (card/saved-card {"item" {"content" {"content" {"Login" {"password" "synthetic-password"}}}}})))
    (is (= {:ending nil :security-code "123"}
           (card/saved-card (card-view {"number" "4-1-1" "verification_number" "123"}))))))

(deftest a-card-ending-is-exactly-four-digits-test
  (doseq [[ending valid?] [["1111" true] ["0042" true] ["111" false] ["11111" false] ["11a1" false]
                           ["" false] [nil false] [1111 false] [:1111 false]]]
    (is (= valid? (card/card-ending? ending)) (pr-str ending))))

(deftest the-expected-card-matches-its-four-last-digits-test
  (doseq [[saved-ending expected matches?] [["1111" "1111" true]
                                            ["1111" "2222" false]
                                            ["1111" "111" false]
                                            [nil nil false]
                                            [nil "1111" false]
                                            ["1111" 1111 false]]]
    (is (= matches? (card/card-ending-matches? {:ending saved-ending} expected))
        (pr-str [saved-ending expected]))))

(defn- refusal
  "Return the ex-data and message of a refusal, or the value when nothing is refused."
  [f]
  (try (f)
       (catch clojure.lang.ExceptionInfo e {:message (ex-message e) :data (ex-data e)})))

(deftest the-security-code-is-released-only-for-the-expected-card-test
  (testing "the expected card's code is returned"
    (is (= "123" (card/card-security-code {:ending "1111" :security-code "123"} "1111"))))
  (testing "another card is refused and the refusal never carries the code"
    (is (match? {:data {:reason :wrong-card} :leaked? false}
                (let [outcome (refusal #(card/card-security-code {:ending "2222" :security-code "123"} "1111"))]
                  (assoc outcome :leaked? (boolean (re-find #"123" (pr-str outcome))))))))
  (testing "a card without a code, or with a blank one, is refused"
    (doseq [code [nil "" "   "]]
      (is (match? {:data {:reason :credential-missing}}
                  (refusal #(card/card-security-code {:ending "1111" :security-code code} "1111")))
          (pr-str code))))
  (testing "a wrong card is refused before its missing code is noticed"
    (is (match? {:data {:reason :wrong-card}}
                (refusal #(card/card-security-code {:ending "2222" :security-code nil} "1111"))))))

(def ^:private checkout-page
  {:id "PAGE-1" :type "page" :url "https://shop.example/checkout?step=pay"})

(def ^:private card-field
  {:id "FRAME-1" :type "iframe" :url "https://fields.pay.example/secure?form=1" :parentId "PAGE-1"})

(def ^:private checkout
  {:page-origins ["https://shop.example"] :field-origin "https://fields.pay.example"})

(deftest the-card-field-is-the-one-secure-frame-inside-a-checkout-page-test
  (testing "the frame on the field origin whose parent is a page on a checkout origin is chosen"
    (is (= card-field (card/card-code-frame [checkout-page card-field] checkout))))
  (testing "origins compare by scheme, host and port, with default ports and paths ignored"
    (is (= card-field (card/card-code-frame [checkout-page card-field]
                                            {:page-origins ["https://other.example" "https://shop.example:443/"]
                                             :field-origin "https://fields.pay.example/any/path"})))))

(deftest a-card-field-that-is-not-exactly-one-is-refused-test
  (doseq [[situation targets request found]
          [["no frame" [checkout-page] checkout 0]
           ["the frame sits in a page of another origin"
            [(assoc checkout-page :url "https://shop.example.invalid/") card-field] checkout 0]
           ["the frame has another origin" [checkout-page (assoc card-field :url "https://pay.example.invalid/")]
            checkout 0]
           ["the parent on the checkout origin is a frame, not a page"
            [(assoc checkout-page :type "iframe") card-field] checkout 0]
           ["the frame names no parent" [checkout-page (dissoc card-field :parentId)] checkout 0]
           ["a page without an id cannot be a frame's parent"
            [(dissoc checkout-page :id) (dissoc card-field :parentId)] checkout 0]
           ["an unreadable field origin matches no unreadable frame URL"
            [checkout-page (assoc card-field :url "not a url")] (assoc checkout :field-origin "also not a url") 0]
           ["no checkout origin is given" [checkout-page card-field] (assoc checkout :page-origins []) 0]
           ["the page is not a frame of the field origin" [checkout-page (assoc card-field :type "page")] checkout 0]
           ["two frames could receive the code"
            [checkout-page card-field (assoc card-field :id "FRAME-2")] checkout 2]]]
    (is (match? {:data {:reason :card-field-not-found :found found}}
                (refusal #(card/card-code-frame targets request)))
        situation)))
