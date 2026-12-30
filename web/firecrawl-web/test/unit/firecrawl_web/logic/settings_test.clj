(ns firecrawl-web.logic.settings-test
  (:require [clojure.test :refer [deftest is testing]]
            [firecrawl-web.logic.settings :as settings]))

(def ^:private usable-settings
  {:api-url "https://api.provider.example/v2"
   :api-key-command ["print-key" "provider"]
   :timeout-ms 1000
   :max-wait-ms 0
   :concurrency {:max :auto :leave-free 1 :max-wait-ms 60000}
   :budget {:max-credits-per-month 800
            :credit-floor 500
            :timezone "Europe/Lisbon"
            :ledger "/home/user/usage.sqlite"}
   :region {:read ["US"] :search "US"}
   :search {:limit 5 :max-characters 400}
   :page {:max-pages 20 :inline-characters 15000}
   :ask {:max-characters 2000}
   :alexandria {:mode :free :max-suggestions 2 :max-credits-per-call 5 :deny ["*/people" "a-b" "a/b_c"]}
   :manual {:max-credits 50 :max-wait-ms 600000}
   :cache {:enabled true :dir "/home/user/cache" :min-bytes 20000 :max-entry-bytes 10000000 :max-total-bytes 500000000
           :ttl-hours {:page 24 :search 1 :manual 720 :tool 24} :host-ttl-hours {"docs.example" 720} :keep-expired-hours
           168
           :stale-if-error true}
   :costly-sites {"social.example" 21}
   :excluded-sites ["shop.example"]
   :allowed-sites []})

(defn- refused-setting
  "The setting named by the refusal of settings with one value changed; nil when they are accepted."
  [path value]
  (try
    (settings/checked (assoc-in usable-settings path value))
    nil
    (catch clojure.lang.ExceptionInfo refusal
      (when (= :invalid-setting (:reason (ex-data refusal)))
        (:setting (ex-data refusal))))))

(deftest a-local-file-adds-to-the-public-settings
  (testing "a local value wins, its siblings stay, and excluded sites add up"
    (is (= {:budget {:max-credits-per-month 2300 :credit-floor 500}
            :alexandria {:mode :paid :deny ["*/people" "closed"]}
            :excluded-sites ["shop.example" "market.example"]
            :allowed-sites ["docs.shop.example" "help.market.example"]
            :region {:read ["BR"] :search "US"}}
           (settings/merged {:budget {:max-credits-per-month 800 :credit-floor 500}
                             :alexandria {:mode :free :deny ["*/people"]}
                             :excluded-sites ["shop.example"]
                             :allowed-sites ["docs.shop.example"]
                             :region {:read ["US"] :search "US"}}
                            {:budget {:max-credits-per-month 2300}
                             :alexandria {:mode :paid :deny ["closed"]}
                             :excluded-sites ["market.example" "shop.example"]
                             :allowed-sites ["help.market.example"]
                             :region {:read ["BR"]}}))))
  (testing "a local nil removes the monthly limit"
    (is (= {:budget {:max-credits-per-month nil}}
           (settings/merged {:budget {:max-credits-per-month 800}} {:budget {:max-credits-per-month nil}}))))
  (testing "no local file changes nothing"
    (is (= usable-settings (settings/merged usable-settings nil)))))

(deftest a-local-value-of-the-wrong-kind-is-kept-so-the-check-can-refuse-it
  (is (= {:region nil}
         (settings/merged {:region {:read ["US"] :search "US"}} {:region nil})))
  (is (= {:excluded-sites "market.example"}
         (settings/merged {:excluded-sites ["shop.example"]} {:excluded-sites "market.example"}))))

(deftest usable-settings-are-accepted
  (is (= usable-settings (settings/checked usable-settings)))
  (is (= [] (keep (fn [[path value]] (refused-setting path value))
                  [[[:api-url] "http://127.0.0.1:8080"]
                   [[:budget :max-credits-per-month] nil]
                   [[:budget :max-credits-per-month] 0]
                   [[:budget :credit-floor] 0]
                   [[:budget :credit-floor] nil]
                   [[:max-wait-ms] 30000]
                   [[:concurrency :max] 1]
                   [[:concurrency :leave-free] 0]
                   [[:concurrency :max-wait-ms] 0]
                   [[:search :limit] 1]
                   [[:search :limit] 100]
                   [[:search :max-characters] 100]
                   [[:search :max-characters] 20000]
                   [[:ask :max-characters] 100]
                   [[:ask :max-characters] 20000]
                   [[:page :max-pages] 1]
                   [[:page :max-pages] 1000]
                   [[:page :inline-characters] 100]
                   [[:region :read] ["US" "BR"]]
                   [[:excluded-sites] []]]))))

(deftest an-unusable-setting-is-refused-by-name
  (doseq [[path values] {[:api-url] [nil "" "http://api.provider.example" "ftp://127.0.0.1" "not an address"]
                         [:api-key-command] [nil [] "print-key" ["print-key" ""] [1]]
                         [:timeout-ms] [nil 0 -1 "1000"]
                         [:budget :max-credits-per-month] [-1 "800" 8.5 false]
                         [:max-wait-ms] [nil -1 "30000"]
                         [:budget :credit-floor] [-1 "500"]
                         [:concurrency :max] [nil 0 -1 "4" :free]
                         [:concurrency :leave-free] [nil -1]
                         [:concurrency :max-wait-ms] [nil -1]
                         [:costly-sites] [nil ["social.example"] {"social.example" 0} {"https://social.example" 5}
                                          {"social.example" 5 "video.example" 0}]
                         [:budget :timezone] [nil "" "Lisbon" 1]
                         [:budget :ledger] [nil "" "usage.sqlite" "${HERMES_HOME}/usage.sqlite"]
                         [:region :read] [nil [] ["us"] ["USA"] ["US" "br"] "US"]
                         [:region :search] [nil "" "us" ["US"]]
                         [:search :limit] [nil 0 101 "5"]
                         [:search :max-characters] [nil 99 20001 "400"]
                         [:page :max-pages] [nil 0 1001 "20"]
                         [:page :inline-characters] [nil 0 99 "15000"]
                         [:cache :enabled] [nil "yes"]
                         [:cache :ttl-hours :manual] [nil -1]
                         [:cache :ttl-hours :tool] [nil -1]
                         [:alexandria :mode] [nil "free" :all]
                         [:alexandria :max-suggestions] [nil -1]
                         [:alexandria :max-credits-per-call] [nil -1 "5"]
                         [:alexandria :deny] [nil "a" [""] ["a b"] ["a" nil]]
                         [:ask :max-characters] [nil 99 20001]
                         [:manual :max-credits] [nil -1 "50"]
                         [:manual :max-wait-ms] [nil 0 "9"]
                         [:cache :stale-if-error] [nil "yes"]
                         [:cache :dir] [nil "cache" "${HERMES_HOME}/cache"]
                         [:cache :min-bytes] [nil -1]
                         [:cache :max-entry-bytes] [nil 0]
                         [:cache :max-total-bytes] [nil 0]
                         [:cache :keep-expired-hours] [nil -1]
                         [:cache :ttl-hours :page] [nil -1 0.5]
                         [:cache :ttl-hours :search] [nil -1]
                         [:cache :host-ttl-hours] [nil [] {"https://docs.example" 1} {"docs.example" -1} {:docs 1}
                                                   {"docs.example" 1 "help.example" -1}]
                         [:excluded-sites] [nil "shop.example" [""] [nil] ["https://shop.example"] ["shop.example/x"]]
                         [:allowed-sites] [nil "shop.example" ["*.shop.example"]]}
          value values]
    (is (= path (refused-setting path value)) (pr-str path value))))
