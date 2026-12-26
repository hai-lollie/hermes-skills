(ns shopping-protocol.logic.public-suffix-test
  (:require [clojure.test :refer [deftest is testing]]
            [shopping-protocol.logic.public-suffix :as public-suffix]))

(def ^:private rules
  (public-suffix/rule-set (str "// ===BEGIN ICANN DOMAINS===\n"
                               "// a comment line\n"
                               "\n"
                               "com\n"
                               "co.jp\n"
                               "*.ck\n"
                               "!www.ck\n"
                               "рф\n"
                               "// ===BEGIN PRIVATE DOMAINS===\n"
                               "myshopify.com   text after whitespace is ignored\n"
                               "  github.io\n")))

(deftest listed-rules-are-public-suffixes
  (doseq [domain ["com" "co.jp" "myshopify.com" "github.io" "CO.JP"]]
    (testing domain
      (is (true? (public-suffix/public-suffix? rules domain))))))

(deftest a-site-under-a-public-suffix-is-not-one
  (doseq [domain ["example.com" "shop.example.co.jp" "store.myshopify.com" "shop.example" "www.co.jp.example"]]
    (testing domain
      (is (false? (public-suffix/public-suffix? rules domain))))))

(deftest a-wildcard-rule-makes-every-name-below-it-a-public-suffix
  (is (true? (public-suffix/public-suffix? rules "anything.ck")))
  (is (false? (public-suffix/public-suffix? rules "shop.anything.ck"))))

(deftest an-exception-rule-names-a-site-not-a-public-suffix
  (is (false? (public-suffix/public-suffix? rules "www.ck"))))

(deftest a-single-label-is-a-public-suffix-even-when-unlisted
  (is (true? (public-suffix/public-suffix? rules "example"))))

(deftest unicode-rules-match-their-ascii-form
  (is (true? (public-suffix/public-suffix? rules "xn--p1ai"))))

(deftest comments-and-blank-lines-are-not-rules
  (is (= {:suffixes #{"com" "co.jp" "xn--p1ai" "myshopify.com" "github.io"}
          :wildcards #{"ck"}
          :exceptions #{"www.ck"}}
         rules)))

(deftest a-domain-with-a-rule-below-it-has-public-suffixes-below
  (doseq [domain ["com" "jp" "ck" "COM"]]
    (testing domain
      (is (true? (public-suffix/suffixes-below? rules domain))))))

(deftest a-domain-without-a-rule-below-it-has-no-public-suffixes-below
  (doseq [domain ["example.com" "myshopify.com" "co.jp" "shop.ck" "www.ck" "hub.io"]]
    (testing domain
      (is (false? (public-suffix/suffixes-below? rules domain))))))
