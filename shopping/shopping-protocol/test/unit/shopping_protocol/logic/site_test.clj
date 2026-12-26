(ns shopping-protocol.logic.site-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.logic.site :as site]))

(def ^:private allowlist ["shop.example" "market.example.com.br"])

(deftest an-allowlisted-https-page-may-be-used-for-buying
  (is (match? {:allowed? true :host "shop.example" :allowlist-entry "shop.example"}
              (site/purchase-verdict allowlist "https://shop.example/item/1"))))

(deftest subdomains-of-an-allowlisted-site-are-the-same-site
  (is (match? {:allowed? true :host "www.market.example.com.br" :allowlist-entry "market.example.com.br"}
              (site/purchase-verdict allowlist "https://WWW.Market.Example.com.br./p/42"))))

(deftest every-other-site-is-refused-by-default
  (doseq [[url host] [["https://evil-shop.example/item" "evil-shop.example"]
                      ["https://shop.example.evil.invalid/item" "shop.example.evil.invalid"]
                      ["https://shop.example@evil.invalid/item" "evil.invalid"]
                      ["https://192.0.2.10/item" "192.0.2.10"]]]
    (testing url
      (is (match? {:allowed? false :reason :not-on-allowlist :host host}
                  (site/purchase-verdict allowlist url))))))

(deftest a-page-without-https-is-refused-even-when-allowlisted
  (doseq [url ["http://shop.example/item" "ftp://shop.example/item" "//shop.example/item"]]
    (testing url
      (is (match? {:allowed? false :reason :not-https}
                  (site/purchase-verdict allowlist url))))))

(deftest a-page-on-a-non-standard-port-is-refused
  (is (match? {:allowed? false :reason :unexpected-port}
              (site/purchase-verdict allowlist "https://shop.example:8443/item"))))

(deftest a-url-that-cannot-be-read-is-refused
  (doseq [url ["not a url" "" nil "https://"]]
    (testing (pr-str url)
      (is (match? {:allowed? false :reason :malformed-url}
                  (site/purchase-verdict allowlist url))))))

(deftest an-empty-allowlist-refuses-every-site
  (is (match? {:allowed? false :reason :not-on-allowlist}
              (site/purchase-verdict [] "https://shop.example/item"))))
