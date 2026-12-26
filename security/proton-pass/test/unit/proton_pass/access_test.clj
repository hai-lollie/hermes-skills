(ns proton-pass.access-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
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

(deftest sign-in-origins-are-the-item-urls-alone-unless-the-www-variant-is-switched-on-test
  (let [item-urls ["https://example.com/login" "https://www.shop.example/" "not a url"]]
    (doseq [origin-rules [nil {} {:www-variant false} {:www-variant nil} {:www-variant "true"} {:www-variant 1}
                          {:other-rule true} true]]
      (is (= item-urls (access/sign-in-origins origin-rules item-urls)) (pr-str origin-rules)))))

(defn- allowed-with-the-www-variant?
  "Tell whether a page is allowed for one item URL when the www variant is switched on."
  [item-url page-url]
  (access/origin-allowed? (access/sign-in-origins {:www-variant true} [item-url]) page-url))

(deftest an-item-url-also-allows-its-host-with-one-leading-www-label-added-test
  (doseq [[item-url page-url] [["https://example.com/login" "https://www.example.com/account/sign-in?next=1"]
                               ["https://example.com/login" "https://example.com/"]
                               ["https://shop.example:8443/" "https://www.shop.example:8443/login"]
                               ["https://example.com:443/" "https://www.example.com/"]
                               ["https://Example.COM/" "https://WWW.example.com/"]
                               ["https://login.example.com/" "https://www.login.example.com/"]]]
    (is (true? (allowed-with-the-www-variant? item-url page-url)) (pr-str [item-url page-url]))))

(deftest an-item-url-on-a-www-host-also-allows-the-host-with-that-one-label-removed-test
  (doseq [[item-url page-url] [["https://www.example.com/login" "https://example.com/account"]
                               ["https://www.shop.example:8443/" "https://shop.example:8443/"]
                               ["https://WWW.Example.com/" "https://example.COM/"]
                               ["https://www.www.example.com/" "https://www.example.com/"]]]
    (is (true? (allowed-with-the-www-variant? item-url page-url)) (pr-str [item-url page-url]))))

(deftest the-www-variant-allows-no-other-host-scheme-or-port-test
  (doseq [[item-url page-url] [["https://example.com/" "https://login.example.com/"]
                               ["https://example.com/" "https://m.example.com/"]
                               ["https://example.com/" "https://www2.example.com/"]
                               ["https://example.com/" "https://wwwexample.com/"]
                               ["https://example.com/" "https://www.www.example.com/"]
                               ["https://example.com/" "https://www.example.com.shop.example/"]
                               ["https://example.com/" "https://www.example.com:8443/"]
                               ["https://example.com:8443/" "https://www.example.com/"]
                               ["https://example.com/" "http://www.example.com/"]
                               ["https://www.example.com/" "https://www.www.example.com/"]
                               ["https://www.com/" "https://www.www.com/"]
                               ["https://www.example.com/" "https://login.example.com/"]
                               ["https://www.example.com/" "https://www2.example.com/"]
                               ["https://www.example.com/" "http://example.com/"]
                               ["https://www.example.com:8443/" "https://example.com/"]
                               ["https://www.www.example.com/" "https://example.com/"]
                               ["https://login.example.com/" "https://example.com/"]
                               ["https://m.example.com/" "https://www.example.com/"]
                               ["https://www2.example.com/" "https://example.com/"]
                               ["https://wwwexample.com/" "https://example.com/"]
                               ["http://example.com/" "http://www.example.com/"]
                               ["http://example.com/" "https://www.example.com/"]
                               ["http://www.example.com/" "http://example.com/"]
                               ["http://www.example.com/" "https://example.com/"]
                               ["http://example.com:8080/" "http://www.example.com:8080/"]]]
    (is (false? (allowed-with-the-www-variant? item-url page-url)) (pr-str [item-url page-url]))))

(deftest only-a-host-name-of-several-labels-gets-a-www-variant-test
  (doseq [item-url ["https://192.0.2.7/login" "https://192.0.2.7:8443/" "https://[2001:db8::1]/"
                    "https://[2001:db8::1]:8443/" "https://[::ffff:192.0.2.7]/" "https://localhost/"
                    "https://localhost:8443/" "https://intranet/" "https://2130706433/" "https://example.com./"
                    "https://www/" "https://www./" "https://www.com/" "https://www.localhost:8443/"
                    "https://www.example.com./"]]
    (is (= [item-url] (access/sign-in-origins {:www-variant true} [item-url])) item-url)))

(deftest an-item-url-gets-one-www-variant-with-the-label-removed-or-else-added-test
  (doseq [[item-url variant] [["https://example.com/login" "https://www.example.com"]
                              ["https://www.example.com/" "https://example.com"]
                              ["https://www.www.example.com/" "https://www.example.com"]
                              ["https://wwwexample.com/" "https://www.wwwexample.com"]
                              ["https://www2.example.com:8443/" "https://www.www2.example.com:8443"]]]
    (is (= [item-url variant] (access/sign-in-origins {:www-variant true} [item-url])) item-url)))

(deftest sign-in-origins-keep-every-item-url-and-then-list-the-www-variants-test
  (is (= ["https://example.com/login" "not a url" "https://www.shop.example:8443/" "http://example.com/"
          "https://www.example.com" "https://shop.example:8443"]
         (access/sign-in-origins {:www-variant true}
                                 ["https://example.com/login" "not a url" "https://www.shop.example:8443/"
                                  "http://example.com/"]))))

(deftest an-item-url-on-port-zero-gets-no-www-variant-test
  (doseq [item-url ["https://example.com:0/" "https://www.example.com:0/"]]
    (is (= [item-url] (access/sign-in-origins {:www-variant true} [item-url])) item-url)
    (is (false? (allowed-with-the-www-variant? item-url "https://www.example.com/")) item-url)
    (is (false? (allowed-with-the-www-variant? item-url "https://example.com/")) item-url)))

(deftest a-host-written-in-punycode-gets-its-www-variant-test
  (doseq [[item-url variant] [["https://xn--caf-dma.example.com/login" "https://www.xn--caf-dma.example.com"]
                              ["https://www.xn--caf-dma.example/" "https://xn--caf-dma.example"]
                              ["https://shop.xn--caf-dma:8443/" "https://www.shop.xn--caf-dma:8443"]]]
    (is (= [item-url variant] (access/sign-in-origins {:www-variant true} [item-url])) item-url)))

(deftest a-host-spelled-in-unicode-gets-no-www-variant-test
  (let [unicode-url "https://caf\u00e9.example.com/login"]
    (is (= [unicode-url] (access/sign-in-origins {:www-variant true} [unicode-url]))
        "the Unicode spelling gains nothing")
    (is (= ["https://example.com/" unicode-url "https://www.example.com"]
           (access/sign-in-origins {:www-variant true} ["https://example.com/" unicode-url]))
        "the list is otherwise unchanged")
    (doseq [page-url ["https://www.xn--caf-dma.example.com/" "https://xn--caf-dma.example.com/" unicode-url]]
      (is (false? (allowed-with-the-www-variant? unicode-url page-url)) page-url))))

(defn- host-of-length
  "Build a host name of exactly the given length from short labels, after a prefix and under .example."
  [prefix length]
  (let [suffix ".example"
        labels (apply str (take (- length (count prefix) (count suffix)) (cycle "abcdefghi.")))]
    (str prefix (str/replace labels #"\.$" "x") suffix)))

(deftest a-host-or-variant-longer-than-the-longest-dns-name-gets-no-www-variant-test
  (doseq [[prefix length variant?] [["www." 253 true]
                                    ["www." 254 false]
                                    ["" 249 true]
                                    ["" 250 false]
                                    ["" 253 false]
                                    ["" 254 false]
                                    ["www." 1000 false]]]
    (let [host (host-of-length prefix length)
          item-url (str "https://" host "/login")
          variant (str "https://" (if (= "www." prefix) (subs host 4) (str "www." host)))]
      (is (= length (count host)) (pr-str [prefix length]))
      (is (= (cond-> [item-url] variant? (conj variant))
             (access/sign-in-origins {:www-variant true} [item-url]))
          (pr-str [prefix length])))))

(deftest a-host-of-a-hundred-thousand-characters-leaves-the-item-urls-unchanged-test
  (doseq [[label-run last-label] [["a." "com"] ["www." "com"] ["1." "com"]]]
    (let [host (str (apply str (repeat (quot 100000 (count label-run)) label-run)) last-label)
          item-urls ["https://example.com/" (str "https://" host "/")]]
      (is (= (conj item-urls "https://www.example.com")
             (try (access/sign-in-origins {:www-variant true} item-urls)
                  (catch StackOverflowError thrown (class thrown))))
          (str "labels of " (pr-str label-run))))))

(deftest only-a-port-a-browser-can-be-on-keeps-its-www-variant-test
  (doseq [[item-url variant] [["https://example.com:1/" "https://www.example.com:1"]
                              ["https://example.com:65535/" "https://www.example.com:65535"]
                              ["https://www.example.com:65535/" "https://example.com:65535"]
                              ["https://example.com:65536/" nil]
                              ["https://www.example.com:65536/" nil]
                              ["https://example.com:99999/" nil]
                              ["https://example.com:0/" nil]]]
    (is (= (cond-> [item-url] variant (conj variant))
           (access/sign-in-origins {:www-variant true} [item-url]))
        item-url)))

(deftest origin-rules-that-are-absent-or-well-formed-are-returned-test
  (doseq [[holder rules] [[{} nil]
                          [nil nil]
                          [{:timeout-ms 1000} nil]
                          [{:origin-rules {}} {}]
                          [{:origin-rules {:www-variant false}} {:www-variant false}]
                          [{:origin-rules {:www-variant true}} {:www-variant true}]
                          [{:origin-rules {:later-rule "anything"}} {:later-rule "anything"}]]]
    (is (= rules (access/origin-rules holder)) (pr-str holder))))

(deftest malformed-origin-rules-are-refused-without-repeating-the-value-test
  (doseq [malformed [nil "on" true false 1 :yes [] [:www-variant true] #{:www-variant}
                     {:www-variant "true"} {:www-variant "false"} {:www-variant 1} {:www-variant 0}
                     {:www-variant :yes} {:www-variant nil} {:www-variant {}} {:www-variant [true]}]]
    (let [refusal (try (access/origin-rules {:origin-rules malformed})
                       (catch clojure.lang.ExceptionInfo thrown thrown))]
      (is (= {:reason :invalid-setting :setting :origin-rules} (ex-data refusal)) (pr-str malformed))
      (is (= "The :origin-rules setting is invalid: set its :www-variant to true or false in config.local.edn"
             (ex-message refusal))
          (pr-str malformed)))))
