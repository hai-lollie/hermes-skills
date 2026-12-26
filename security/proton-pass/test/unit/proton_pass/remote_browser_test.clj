(ns proton-pass.remote-browser-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test :refer [match?]]
            [proton-pass.logic.remote-browser :as remote-browser]))

(def ^:private allowed-hosts ["cloud.example" "browsers.example"])

(def ^:private address "wss://browsers.example/cdp?token=synthetic-token")

(defn- outcome
  "The address a host list accepts, or the refusal's data together with its message."
  [hosts address-text]
  (try
    (remote-browser/browser-address hosts address-text)
    (catch clojure.lang.ExceptionInfo refusal
      (assoc (ex-data refusal) :message (ex-message refusal)))))

(deftest a-wss-address-on-a-listed-host-is-the-browser-address-test
  (testing "the address is returned as written, without the whitespace a file adds around it"
    (is (= {:as-written address
            :from-a-file address
            :another-port "wss://browsers.example:8443/cdp"
            :host-in-capitals "wss://Browsers.EXAMPLE/cdp"
            :listed-in-capitals address
            :listed-in-a-set address
            :scheme-in-capitals "WSS://browsers.example/cdp"}
           {:as-written (outcome allowed-hosts address)
            :from-a-file (outcome allowed-hosts (str "  " address "\n"))
            :another-port (outcome allowed-hosts "wss://browsers.example:8443/cdp")
            :host-in-capitals (outcome allowed-hosts "wss://Browsers.EXAMPLE/cdp")
            :listed-in-capitals (outcome ["Browsers.Example"] address)
            :listed-in-a-set (outcome #{"cloud.example" "browsers.example"} address)
            :scheme-in-capitals (outcome allowed-hosts "WSS://browsers.example/cdp")}))))

(deftest text-that-is-not-a-wss-address-is-refused-test
  (doseq [address-text [nil "" "  \n"
                        "ws://browsers.example/cdp?token=synthetic-token"
                        "https://browsers.example/cdp?token=synthetic-token"
                        "http://browsers.example/cdp?token=synthetic-token"
                        "browsers.example/cdp?token=synthetic-token"
                        "wss:browsers.example/cdp?token=synthetic-token"
                        "wss:///cdp?token=synthetic-token"
                        "wss://browsers example/cdp?token=synthetic-token"]]
    (is (match? {:reason :invalid-remote-browser} (outcome allowed-hosts address-text))
        (pr-str address-text))))

(deftest an-address-on-a-host-that-is-not-listed-is-refused-test
  (testing "only the exact host counts: no other site, subdomain, look-alike or credentials part"
    (doseq [[host address-text] {"other.example" "wss://other.example/cdp?token=synthetic-token"
                                 "eu.browsers.example" "wss://eu.browsers.example/cdp?token=synthetic-token"
                                 "browsers.example.attacker.example"
                                 "wss://browsers.example.attacker.example/cdp?token=synthetic-token"
                                 "attacker.example" "wss://browsers.example@attacker.example/cdp?token=synthetic-token"
                                 "browsers.example." "wss://browsers.example./cdp?token=synthetic-token"}]
      (is (match? {:reason :remote-browser-not-allowed :host host} (outcome allowed-hosts address-text))
          (pr-str address-text))))
  (testing "no listed host, or a list that is not a list of hosts, allows no remote browser"
    (doseq [hosts [nil [] #{} [""] [nil] "browsers.example" [:browsers.example]
                   {"browsers.example" "browsers.example"}]]
      (is (match? {:reason :remote-browser-not-allowed :host "browsers.example"} (outcome hosts address))
          (pr-str hosts)))))

(deftest a-refusal-never-repeats-the-address-test
  (doseq [address-text ["ws://browsers.example/cdp?token=synthetic-token"
                        "wss://other.example/cdp?token=synthetic-token"
                        "wss://synthetic-token@other.example/cdp"
                        "wss://browsers example/cdp?token=synthetic-token"]]
    (is (not (str/includes? (pr-str (outcome allowed-hosts address-text)) "synthetic-token"))
        (pr-str address-text))))

(def ^:private own-private-file {:uid 1000 :mode 0100600})

(deftest only-a-regular-file-of-this-user-that-nobody-else-can-reach-is-private-test
  (testing "a regular file of this user with no access for group or others is private"
    (is (= [true true]
           (mapv #(remote-browser/private-file? % 1000) [own-private-file {:uid 1000 :mode 0100400}]))))
  (testing "another owner, any access for group or others, or anything but a regular file is not private"
    (doseq [[problem attributes] {:another-owner {:uid 1001 :mode 0100600}
                                  :group-reads {:uid 1000 :mode 0100640}
                                  :group-writes {:uid 1000 :mode 0100620}
                                  :others-read {:uid 1000 :mode 0100604}
                                  :others-write {:uid 1000 :mode 0100602}
                                  :others-execute {:uid 1000 :mode 0100601}
                                  :symbolic-link {:uid 1000 :mode 0120600}
                                  :directory {:uid 1000 :mode 0040700}
                                  :named-pipe {:uid 1000 :mode 0010600}}]
      (is (false? (remote-browser/private-file? attributes 1000)) (pr-str problem)))))

(deftest the-browsers-own-targets-read-like-a-devtools-listing-test
  (is (= [{:id "PAGE-1" :targetId "PAGE-1" :type "page" :url "https://shop.example/checkout"}
          {:id "FRAME-1" :targetId "FRAME-1" :type "iframe" :url "https://fields.example/secure" :parentId "PAGE-1"}]
         (remote-browser/listed-targets
          [{:targetId "PAGE-1" :type "page" :url "https://shop.example/checkout"}
           {:targetId "FRAME-1" :type "iframe" :url "https://fields.example/secure" :parentId "PAGE-1"}]))))
