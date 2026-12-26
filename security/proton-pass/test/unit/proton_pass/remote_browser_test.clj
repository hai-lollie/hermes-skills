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

(deftest only-a-directory-of-this-user-that-nobody-else-can-write-keeps-a-file-private-test
  (testing "a directory of this user that group and others cannot write is private, readable by them or not"
    (is (= [true true true]
           (mapv #(remote-browser/private-directory? % 1000)
                 [{:uid 1000 :mode 0040700} {:uid 1000 :mode 0040755} {:uid 1000 :mode 0040500}]))))
  (testing "another owner, write access for group or others, or anything but a directory is not private"
    (doseq [[problem attributes] {:another-owner {:uid 0 :mode 0040755}
                                  :shared-with-sticky-bit {:uid 0 :mode 0041777}
                                  :group-writes {:uid 1000 :mode 0040770}
                                  :others-write {:uid 1000 :mode 0040702}
                                  :regular-file {:uid 1000 :mode 0100700}
                                  :symbolic-link {:uid 1000 :mode 0120700}}]
      (is (false? (remote-browser/private-directory? attributes 1000)) (pr-str problem)))))

(defn- protocol-outcome
  "What a protocol reading returns, or the data of its refusal."
  [reading]
  (try (reading) (catch clojure.lang.ExceptionInfo refusal (ex-data refusal))))

(deftest the-browsers-own-targets-read-like-a-devtools-listing-test
  (testing "each target the browser reports is offered with its :id, as a DevTools listing has it"
    (is (= [{:id "PAGE-1" :targetId "PAGE-1" :type "page" :url "https://shop.example/checkout"}
            {:id "FRAME-1" :targetId "FRAME-1" :type "iframe" :url "https://fields.example/secure" :parentId "PAGE-1"}]
           (remote-browser/listed-targets
            {:targetInfos [{:targetId "PAGE-1" :type "page" :url "https://shop.example/checkout"}
                           {:targetId "FRAME-1" :type "iframe" :url "https://fields.example/secure"
                            :parentId "PAGE-1"}]}))))
  (testing "a browser without targets offers none, and a target without an id of its own is left out"
    (is (= {:no-targets [] :without-ids [{:id "PAGE-1" :targetId "PAGE-1" :type "page"}]}
           {:no-targets (remote-browser/listed-targets {:targetInfos []})
            :without-ids (remote-browser/listed-targets
                          {:targetInfos [{:type "page"} {:targetId "" :type "page"} {:targetId 7 :type "page"}
                                         "text" nil {:targetId "PAGE-1" :type "page"}]})})))
  (testing "an answer that lists no targets at all is not a DevTools answer"
    (doseq [answer [nil {} {:targetInfos nil} {:targetInfos "PAGE-1"} {:targetInfos {:targetId "PAGE-1"}} "text"]]
      (is (= {:reason :devtools-error :method "Target.getTargets"}
             (protocol-outcome #(remote-browser/listed-targets answer)))
          (pr-str answer)))))

(deftest only-a-named-session-is-an-attached-one-test
  (testing "the session the browser names for the attached target is the one to send commands in"
    (is (= "SESSION-1" (remote-browser/attached-session {:sessionId "SESSION-1"}))))
  (testing "an answer that names no session is refused, so no command is ever sent outside one"
    (doseq [answer [nil {} {:sessionId nil} {:sessionId ""} {:sessionId "  "} {:sessionId 7} {:sessionId false} "text"]]
      (is (= {:reason :devtools-error :method "Target.attachToTarget"}
             (protocol-outcome #(remote-browser/attached-session answer)))
          (pr-str answer)))))

(deftest a-browsers-error-is-described-without-its-own-words-test
  (testing "only a whole-number code is kept from what the browser says about a failed command"
    (is (= {:with-code {:reason :devtools-error :method "DOM.focus" :code -32000}
            :without-code {:reason :devtools-error :method "DOM.focus"}
            :code-is-text {:reason :devtools-error :method "DOM.focus"}
            :not-a-map {:reason :devtools-error :method "DOM.focus"}}
           {:with-code (remote-browser/command-failure
                        "DOM.focus" {:code -32000 :message "synthetic-token" :data "synthetic-token"})
            :without-code (remote-browser/command-failure "DOM.focus" {:message "synthetic-token"})
            :code-is-text (remote-browser/command-failure "DOM.focus" {:code "synthetic-token"})
            :not-a-map (remote-browser/command-failure "DOM.focus" "synthetic-token")}))))

(deftest an-address-is-read-only-from-a-small-file-test
  (is (= {:at-the-limit false :over-the-limit true :empty false}
         {:at-the-limit (remote-browser/oversized? remote-browser/address-file-limit)
          :over-the-limit (remote-browser/oversized? (inc remote-browser/address-file-limit))
          :empty (remote-browser/oversized? 0)}))
  (is (= 4096 remote-browser/address-file-limit)))
