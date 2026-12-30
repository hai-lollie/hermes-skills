(ns firecrawl-web.logic.site-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [firecrawl-web.logic.site :as site])
  (:import [java.util Locale]))

(def ^:private site-rules
  {:excluded-sites ["shop.example" "market.example"]
   :allowed-sites ["docs.shop.example"]})

(defn- groups-other-than
  "The addresses that are not excluded for the expected reason, with the reason found."
  [expected addresses]
  (into {}
        (keep (fn [address]
                (let [found (site/exclusion site-rules address)]
                  (when (not= expected found) [address found]))))
        addresses))

(deftest addresses-of-this-machine-are-excluded
  (is (= {} (groups-other-than :this-machine
                               ["http://localhost" "http://LOCALHOST:8080/x" "http://localhost./"
                                "http://app.localhost/"
                                "http://127.0.0.1/" "http://127.255.255.254/" "http://0.0.0.0/"
                                "http://[::1]/" "http://[::]/" "http://[::ffff:127.0.0.1]/"
                                "http://[::ffff:7f00:1]/"]))))

(deftest addresses-of-the-local-network-are-excluded
  (is (= {} (groups-other-than :local-network
                               ["http://10.0.0.1/" "http://10.255.255.255/" ; public-scan: allow
                                "http://172.16.0.1/" "http://172.31.255.255/" ; public-scan: allow
                                "http://192.168.0.1/" "http://[::ffff:192.168.0.1]/" ; public-scan: allow
                                "http://169.254.169.254/" "http://[fc00::1]/" "http://[fdff::1]/"
                                "http://[fe80::1]/" "http://[febf::1]/"]))))

(deftest names-that-only-a-local-network-knows-are-excluded
  (is (= {} (groups-other-than :local-name
                               ["http://router/" "http://printer.local/" "http://nas.lan/" "http://api.internal/"
                                "http://box.home.arpa/" "http://NAS.LAN./"]))))

(deftest vpn-addresses-are-excluded
  (is (= {} (groups-other-than :vpn
                               ["http://100.64.0.1/" "http://100.127.255.255/" ; public-scan: allow
                                "http://[fd7a:115c:a1e0::1]/" "https://box.tailnet.ts.net/"]))))

(deftest ipv6-forms-that-can-hide-a-local-address-are-excluded
  (testing "IPv4 addresses wrapped in IPv6, and blocks that are not public"
    (is (= {} (groups-other-than :unclear-address
                                 ["http://[::ffff:0:127.0.0.1]/" "http://[64:ff9b::7f00:1]/" "http://[2002:7f00:1::]/"
                                  "http://[1fff::1]/"]))))
  (testing "a network card named after the address changes nothing"
    (is (= {} (groups-other-than :local-network ["http://[fe80::1%25eth0]/" "http://[fe80::1%eth0]/"])))
    (is (= {} (groups-other-than :this-machine ["http://[::1%251]/"])))))

(deftest configured-sites-are-excluded-with-their-subdomains
  (is (= {} (groups-other-than :configured-site
                               ["https://shop.example/item" "https://www.shop.example/" "https://SHOP.example./"
                                "https://a.b.market.example/"]))))

(deftest a-configured-site-may-be-a-public-number
  (let [group (partial site/exclusion {:excluded-sites ["192.0.2.7" "192.0.2.8"]
                                       :allowed-sites ["192.0.2.8" "127.0.0.1"]})]
    (is (= [:configured-site nil nil :this-machine]
           (map group ["https://192.0.2.7/" "https://192.0.2.8/" "https://192.0.2.9/" "http://127.0.0.1/"])))
    (testing "also when it is written as an IPv6 address"
      (is (= [:configured-site nil :this-machine]
             (map group ["https://[::ffff:192.0.2.7]/" "https://[::ffff:c000:208]/" "http://[::ffff:127.0.0.1]/"]))))))

(deftest addresses-that-hide-where-they-lead-are-excluded
  (testing "numbers written in an unusual way, and text that is not a web address"
    (is (= {} (groups-other-than :unclear-address
                                 ["http://2130706433/" "http://127.1/" "http://0x7f.0.0.1/" "http://0177.0.0.1/"
                                  "http://999.1.1.1/" "ftp://site.example/" "file:///etc/hosts" "site.example"
                                  "http:///x" "" nil "http://bad host/"])))))

(deftest addresses-carrying-a-secret-are-excluded
  (is (= {} (groups-other-than :carries-secret
                               ["https://user:word@site.example/" "https://user@site.example/"
                                "https://site.example/x?token=abc" "https://site.example/x?a=1&ACCESS_TOKEN=abc"
                                "https://site.example/?api_key=abc" "https://site.example/?api-key=abc"
                                "https://site.example/?X-Amz-Signature=abc" "https://site.example/?password=abc"
                                "https://site.example/?PHPSESSID=abc" "https://site.example/?session_id=abc"
                                "https://site.example/#access_token=abc" "https://site.example/?to%6Ben=abc"])))
  (testing "words that only look alike, and names without a value, stay allowed"
    (is (= {} (groups-other-than nil
                                 ["https://site.example/token?page=2" "https://site.example/?q=token"
                                  "https://site.example/?tokenizer=bpe" "https://site.example/?token="
                                  "https://site.example/#passwords"])))))

(defn- in-turkish
  "What an action returns on a system set to Turkish, where I is not the capital of i."
  [action]
  (let [usual (Locale/getDefault)]
    (try
      (Locale/setDefault (Locale/forLanguageTag "tr-TR"))
      (action)
      (finally (Locale/setDefault usual)))))

(deftest the-language-of-the-system-changes-nothing
  (is (= [:configured-site :local-name :carries-secret]
         (in-turkish #(mapv (partial site/exclusion {:excluded-sites ["shipping.example"] :allowed-sites []})
                            ["https://SHIPPING.EXAMPLE/" "http://BOX.INTERNAL/" "https://a.example/?SIGNATURE=x"])))))

(deftest an-address-of-absurd-length-is-refused-without-a-crash
  (let [long-host (str (str/join "." (repeat 50000 "a")) ".example")]
    (is (= {} (groups-other-than :unclear-address [(str "https://" long-host "/")
                                                   (str "https://a.example/" (str/join (repeat 8200 "a")))])))
    (is (= [false false false false true true]
           (map site/site-name? [long-host "example" "a..example" ".a.example" "a.example" "Docs.A-1.example"])))))

(deftest the-longest-name-and-address-still-count
  (let [name-of (fn [length] (str (str/join (repeat (- length 2) "a")) ".b"))
        address-of (fn [length] (let [start "https://a.example/"]
                                  (str start (str/join (repeat (- length (count start)) "a")))))]
    (is (= [true false] (map (comp site/site-name? name-of) [253 254])))
    (is (= [nil :unclear-address]
           (map (comp (partial site/exclusion {:excluded-sites [] :allowed-sites []}) address-of) [8000 8001])))))

(deftest public-addresses-are-not-excluded
  (is (= {} (groups-other-than nil
                               ["https://site.example/" "http://9.255.255.255/" "http://11.0.0.1/"
                                "http://172.15.255.255/"
                                "http://172.32.0.1/" "http://192.167.1.1/" "http://192.169.1.1/"
                                "http://100.63.255.255/"
                                "http://100.128.0.1/" "http://169.253.1.1/" "http://128.0.0.1/" "http://[2001:db8::1]/"
                                "https://notshop.example/" "https://shop.example.org/" "https://docs.shop.example/x"
                                "https://v2.docs.shop.example/" "https://local.example/" "https://notts.net/"]))))

(deftest words-may-not-name-an-excluded-place
  (let [group (partial site/exclusion-among {:excluded-sites ["market.example"] :allowed-sites []})]
    (is (= [:configured-site :configured-site :local-name :local-name :carries-secret]
           (map group ["tea site:market.example" "SITE:www.market.example" "site:a.example site:nas.lan"
                       "see <http://nas.lan/x>" "(https://a.example/ https://a.example/?token=x)"])))
    (is (= [nil nil nil nil nil]
           (map group ["tea" "tea -site:market.example" "website:market.example" "site:br tea site:a..b"
                       "https://a.example/ https://"])))
    (testing "an address counts as a whole, without the punctuation of the sentence around it"
      (is (= [:carries-secret :carries-secret :carries-secret]
             (map group ["https://a.example/report(1)?token=x" "what is 'https://a.example/x'y?token=x'?"
                         "https://a.example/report(1)?token=***"])))
      (is (= [nil nil nil]
             (map group ["see (https://a.example/a_(b))." "[Tea](https://a.example), or **https://b.example**!"
                         "'https://a.example'"]))))
    (testing "an address that cannot be understood is not sent either"
      (is (= [:unclear-address :unclear-address :unclear-address :unclear-address]
             (map group ["https://a.example/?q=a|b&token=x" "http://my_host.lan/" "http://2130706433/"
                         "site:127.1"]))))))
