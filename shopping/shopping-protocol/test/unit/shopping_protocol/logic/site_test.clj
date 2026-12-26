(ns shopping-protocol.logic.site-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.logic.site :as site]))

(def ^:private allowlist ["shop.example" "market.example.com.br"])

(defn- verdict
  "The purchase verdict for a URL under an allowlist."
  [allowlist url]
  (site/purchase-verdict allowlist url))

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

(deftest an-entry-allows-every-host-below-it-however-deep
  (doseq [[url host] [["https://customer-shop.bucket.platform.example/item" "customer-shop.bucket.platform.example"]
                      ["https://bucket.platform.example/item" "bucket.platform.example"]
                      ["https://platform.example/item" "platform.example"]]]
    (testing url
      (is (match? {:allowed? true :host host :allowlist-entry "platform.example"}
                  (verdict ["platform.example"] url))))))

(deftest the-most-specific-allowlist-entry-covers-a-host
  (doseq [allowlist [["platform.example" "shop.platform.example"] ["shop.platform.example" "platform.example"]]]
    (testing (pr-str allowlist)
      (is (match? {:allowed? true :allowlist-entry "shop.platform.example"}
                  (verdict allowlist "https://www.shop.platform.example/item"))))))

(def ^:private two-sites ["shop.example" "pay.shop.example" "other.example"])

(deftest a-review-page-of-the-approved-site-may-take-the-final-click
  (doseq [[page-url approved-site] [["https://www.shop.example/checkout" "shop.example"]
                                    ["https://SHOP.EXAMPLE./checkout" "www.shop.example"]
                                    ["https://checkout.other.example/review" "other.example"]]]
    (testing page-url
      (is (nil? (site/approved-page-problem two-sites page-url approved-site))))))

(deftest a-review-page-that-fails-the-site-check-is-not-allowed
  (doseq [page-url [nil "" "http://www.shop.example/checkout" "https://www.shop.example:8443/checkout"
                    "https://evil.invalid/checkout" "https://shop.example.evil.invalid/checkout" 42]]
    (testing (pr-str page-url)
      (is (= :site-not-allowed (site/approved-page-problem two-sites page-url "shop.example"))))))

(deftest a-review-page-of-another-allowlisted-site-than-the-approved-one-is-not-approved
  (doseq [[page-url approved-site] [["https://www.other.example/checkout" "shop.example"]
                                    ["https://pay.shop.example/checkout" "shop.example"]
                                    ["https://www.shop.example/checkout" "pay.shop.example"]
                                    ["https://www.shop.example/checkout" "evil.invalid"]
                                    ["https://www.shop.example/checkout" nil]
                                    ["https://www.shop.example/checkout" :shop.example]]]
    (testing (pr-str page-url approved-site)
      (is (= :site-not-approved (site/approved-page-problem two-sites page-url approved-site))))))
