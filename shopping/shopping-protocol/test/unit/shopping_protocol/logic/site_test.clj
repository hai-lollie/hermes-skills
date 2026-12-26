(ns shopping-protocol.logic.site-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.logic.public-suffix :as public-suffix]
            [shopping-protocol.logic.site :as site]))

(def ^:private allowlist ["shop.example" "market.example.com.br"])

(def ^:private suffixes
  (public-suffix/rule-set "com\ncom.br\nexample\ns3.af-south-1.amazonaws.com\n*.compute.amazonaws.com\n"))

(defn- verdict
  "The purchase verdict for a URL, judged against a few real Public Suffix List rules."
  [allowlist url]
  (site/purchase-verdict allowlist suffixes url))

(deftest an-allowlisted-https-page-may-be-used-for-buying
  (is (match? {:allowed? true :host "shop.example" :allowlist-entry "shop.example"}
              (verdict allowlist "https://shop.example/item/1"))))

(deftest subdomains-of-an-allowlisted-site-are-the-same-site
  (is (match? {:allowed? true :host "www.market.example.com.br" :allowlist-entry "market.example.com.br"}
              (verdict allowlist "https://WWW.Market.Example.com.br./p/42"))))

(deftest every-other-site-is-refused-by-default
  (doseq [[url host] [["https://evil-shop.example/item" "evil-shop.example"]
                      ["https://shop.example.evil.invalid/item" "shop.example.evil.invalid"]
                      ["https://shop.example@evil.invalid/item" "evil.invalid"]
                      ["https://192.0.2.10/item" "192.0.2.10"]]]
    (testing url
      (is (match? {:allowed? false :reason :not-on-allowlist :host host}
                  (verdict allowlist url))))))

(deftest a-page-without-https-is-refused-even-when-allowlisted
  (doseq [url ["http://shop.example/item" "ftp://shop.example/item" "//shop.example/item"]]
    (testing url
      (is (match? {:allowed? false :reason :not-https}
                  (verdict allowlist url))))))

(deftest a-page-on-a-non-standard-port-is-refused
  (is (match? {:allowed? false :reason :unexpected-port}
              (verdict allowlist "https://shop.example:8443/item"))))

(deftest a-url-that-cannot-be-read-is-refused
  (doseq [url ["not a url" "" nil "https://"]]
    (testing (pr-str url)
      (is (match? {:allowed? false :reason :malformed-url}
                  (verdict allowlist url))))))

(deftest an-empty-allowlist-refuses-every-site
  (is (match? {:allowed? false :reason :not-on-allowlist}
              (verdict [] "https://shop.example/item"))))

(def ^:private platform-allowlist ["amazonaws.com" "amazon.com.br"])

(deftest a-host-below-a-public-suffix-under-the-entry-is-another-site
  (doseq [[url host] [["https://evil-shop.s3.af-south-1.amazonaws.com/item" "evil-shop.s3.af-south-1.amazonaws.com"]
                      ["https://shop.instance.compute.amazonaws.com/item" "shop.instance.compute.amazonaws.com"]
                      ["https://instance.compute.amazonaws.com/item" "instance.compute.amazonaws.com"]
                      ["https://s3.af-south-1.amazonaws.com/item" "s3.af-south-1.amazonaws.com"]]]
    (testing url
      (is (match? {:allowed? false :reason :public-suffix-in-between :host host :allowlist-entry "amazonaws.com"}
                  (verdict platform-allowlist url))))))

(deftest a-host-with-no-public-suffix-below-the-entry-is-the-same-site
  (doseq [[url entry] [["https://www.amazon.com.br/dp/1" "amazon.com.br"] ["https://amazon.com.br/dp/1" "amazon.com.br"]
                       ["https://console.amazonaws.com/item" "amazonaws.com"]
                       ["https://af-south-1.amazonaws.com/item" "amazonaws.com"]]]
    (testing url
      (is (match? {:allowed? true :allowlist-entry entry} (verdict platform-allowlist url))))))

(deftest the-most-specific-allowlist-entry-covers-a-host
  (is (match? {:allowed? true :allowlist-entry "evil-shop.s3.af-south-1.amazonaws.com"}
              (verdict ["amazonaws.com" "evil-shop.s3.af-south-1.amazonaws.com"]
                       "https://www.evil-shop.s3.af-south-1.amazonaws.com/item"))))
