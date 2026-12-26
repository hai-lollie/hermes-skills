(ns proton-pass.access-test
  (:require [clojure.test :refer [deftest is testing]]
            [proton-pass.logic.access :as access]))

(deftest access-reason-must-explain-the-access-test
  (testing "a specific reason is kept, trimmed"
    (is (= "Sign in to Proton Drive" (access/access-reason "  Sign in to Proton Drive " 300))))
  (testing "a blank reason is refused"
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"reason"
                          (access/access-reason "  " 300))))
  (testing "a reason longer than the limit is refused"
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"reason"
                          (access/access-reason (apply str (repeat 301 "a")) 300))))
  (testing "a reason exactly at the limit is kept"
    (is (= 300 (count (access/access-reason (apply str (repeat 300 "a")) 300))))))

(deftest origin-allowed-matches-the-item-origins-exactly-test
  (let [urls ["https://account.proton.me/" "https://protonmail.com" "http://legacy.example.test:80/"]]
    (doseq [[page allowed?] [["https://account.proton.me/login?x=1" true]
                             ["https://protonmail.com/" true]
                             ["https://account.proton.me:443/login" true]
                             ["http://legacy.example.test/" true]
                             ["https://drive.proton.me/" false]
                             ["http://account.proton.me/" false]
                             ["https://account.proton.me.evil.test/" false]
                             ["https://account.proton.me:8443/" false]
                             ["not a url" false]]]
      (is (= allowed? (access/origin-allowed? urls page)) page)))
  (testing "an explicit default port on the stored URL matches the implicit page port"
    (is (access/origin-allowed? ["https://account.proton.me:443/login"] "https://account.proton.me/"))))

(deftest origin-label-drops-default-ports-test
  (is (= "https://account.proton.me" (access/origin-label "https://account.proton.me:443/login")))
  (is (= "https://account.proton.me:8443" (access/origin-label "https://account.proton.me:8443/"))))

(deftest a-value-that-is-not-a-url-string-has-no-origin-test
  (doseq [value [nil 443 :https "https://" "null"]]
    (is (nil? (access/origin-label value)) (pr-str value))
    (is (false? (access/origin-allowed? ["https://shop.example"] value)) (pr-str value))))
