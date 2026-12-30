(ns firecrawl-web.spending-flow-test
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [firecrawl-web.fake-provider :as fake]
            [firecrawl-web.plugin.ledger :as ledger]
            [firecrawl-web.plugin.spending :as spending]
            [state-flow.api :as flow :refer [defflow match?]])
  (:import [java.io IOException]
           [java.time Instant]))

(def ^:private noon (Instant/parse "2026-03-15T12:00:00Z"))
(def ^:private api-key "synthetic-key-0000")

(defn- workbench!
  "A stand-in provider, settings that point at it and a clock the test can move."
  []
  (let [folder (fs/create-temp-dir {:prefix "firecrawl-web-spending"})
        provider (fake/start!)]
    (swap! (:answers provider) assoc "/v2/search" {:status 200 :body {:success true :creditsUsed 2 :data {:web []}}})
    {:folder folder
     :provider provider
     :clock (atom noon)
     :waits (atom [])
     :settings {:api-url (:api-url provider)
                :api-key-command ["echo" api-key]
                :timeout-ms 5000
                :max-wait-ms 30000
                :budget {:max-credits-per-month 10 :credit-floor 500 :timezone "UTC"
                         :ledger (str (fs/path folder "usage.sqlite"))}}}))

(defn- clear-workbench!
  "Stop the provider and delete the test's folder."
  [{:keys [folder provider]}]
  ((:stop! provider))
  (fs/delete-tree folder))

(defn- spend!
  "Make one search through the gate; return its outcome, or the data of its refusal."
  ([bench] (spend! bench (constantly {:text "12345678" :tokens-full 50})))
  ([{:keys [settings clock waits]} outcome-of]
   (try
     (spending/paid! settings {:now! #(deref clock) :sleep! #(swap! waits conj %)}
                     {:via "terminal" :command "search" :host nil :country "US" :most-credits 4}
                     {:method :post :path "/search" :body {:query "tea"}}
                     {:credits-used :creditsUsed :outcome-of outcome-of})
     (catch clojure.lang.ExceptionInfo refusal
       {:refusal (ex-data refusal)}))))

(defn- paths
  "The addresses the provider was asked for, in order."
  [{:keys [provider]}]
  (mapv :path @(:requests provider)))

(defn- booked
  "The calls in the ledger, with what was noted about each."
  [{:keys [settings clock]}]
  (mapv #(select-keys % [:outcome :credits :tokens_returned :tokens_full])
        (ledger/calls-of-month! (:budget settings) @clock)))

(defflow a-paid-call-is-booked-with-its-real-cost-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "the outcome comes back, and the ledger holds the reported credits and the tokens"
             [bench (flow/get-state identity)
              outcome (flow/invoke #(spend! bench))]
             (match? {:outcome {:text "12345678"}
                      :requests [{:method "GET" :path fake/balance-path :key (str "Bearer " api-key) :body nil}
                                 {:method "POST" :path "/v2/search" :key (str "Bearer " api-key) :body {:query "tea"}}]
                      :booked [{:outcome "ok" :credits 2 :tokens_returned 2 :tokens_full 50}]}
                     {:outcome outcome
                      :requests @(:requests (:provider bench))
                      :booked (booked bench)})))

(defflow a-call-past-the-monthly-limit-never-reaches-the-provider-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "two credits used of three leave no room for four"
             [bench (flow/get-state #(assoc-in % [:settings :budget :max-credits-per-month] 5))
              _ (flow/invoke #(spend! bench))
              refused (flow/invoke #(spend! bench))]
             (match? {:refused {:refusal {:reason :monthly-limit :limit 5 :used 2 :needed 4}}
                      :searches 1}
                     {:refused refused
                      :searches (count (filter #{"/v2/search"} (paths bench)))})))

(defflow the-balance-is-kept-above-the-floor-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "a call that could take the balance below the floor is refused before anything is booked"
             [bench (flow/get-state identity)
              refused
              (flow/invoke #(do (swap! (:answers (:provider bench)) assoc fake/balance-path (fake/balance-answer 503))
                                (spend! bench)))
              allowed
              (flow/invoke #(do (swap! (:answers (:provider bench)) assoc fake/balance-path (fake/balance-answer 504))
                                (reset! (:clock bench) (.plusSeconds noon 900))
                                (spend! bench)))]
             (match? {:refused {:refusal {:reason :credit-floor :floor 500 :remaining 503 :needed 4}}
                      :allowed {:text "12345678"}
                      :booked [{:outcome "ok"}]}
                     {:refused refused :allowed allowed :booked (booked bench)})))

(defflow the-balance-is-asked-for-again-only-after-a-quarter-of-an-hour-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "in between, the known balance less the credits booked since is used"
             [bench (flow/get-state #(assoc-in % [:settings :budget :max-credits-per-month] nil))
              refused
              (flow/invoke #(do (swap! (:answers (:provider bench)) assoc fake/balance-path (fake/balance-answer 505))
                                (spend! bench)
                                (swap! (:clock bench) (fn [at] (.plusSeconds at 899)))
                                (spend! bench)))
              paths-before (flow/invoke #(paths bench))
              _ (flow/invoke #(do (swap! (:clock bench) (fn [at] (.plusSeconds at 1)))
                                  (spend! bench)))]
             (match? {:refused {:refusal {:reason :credit-floor :remaining 503}}
                      :before [fake/balance-path "/v2/search"]
                      :after [fake/balance-path "/v2/search" fake/balance-path "/v2/search"]}
                     {:refused refused :before paths-before :after (paths bench)})))

(defflow a-refused-call-costs-nothing-and-hides-the-key-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "however the key is written; only a failure without a word from the provider may have cost something"
             [bench (flow/get-state identity)
              refusals (flow/invoke
                        #(mapv (fn [answer]
                                 (swap! (:answers (:provider bench)) assoc "/v2/search" answer)
                                 (:refusal (spend! bench)))
                               [{:status 400 :body {:success false :error (str "no " api-key)}}
                                {:status 400 :body (str "{\"error\": \"no " (str/replace api-key "-" "\\u002d") "\"}")}
                                {:status 500 :body {:success false :error "broken"}}
                                {:status 400 :body "<html>"} {:status 500 :body "<html>"}]))]
             (match? {:refusals [{:reason :provider-refused :status 400 :message "no <api-key>"}
                                 {:reason :provider-refused :status 400 :message "no <api-key>"}
                                 {:reason :provider-refused :status 500 :message "broken"}
                                 {:reason :provider-refused :status 400} {:reason :provider-refused :status 500}]
                      :booked (conj (vec (repeat 4 {:outcome "failed" :credits 0})) {:outcome "failed" :credits 4})}
                     {:refusals refusals :booked (booked bench)})))

(defflow a-call-with-an-unknown-cost-stays-counted-in-full-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "an answer that cannot be read, and one that reports no credits"
             [bench (flow/get-state identity)
              unreadable
              (flow/invoke #(do (swap! (:answers (:provider bench)) assoc "/v2/search" {:status 200 :body "<html>"})
                                (spend! bench)))
              silent
              (flow/invoke #(do (swap! (:answers (:provider bench)) assoc "/v2/search"
                                       {:status 200 :body {:success true}})
                                (spend! bench)))]
             (match? {:unreadable {:refusal {:reason :unexpected-answer}}
                      :silent {:text "12345678"}
                      :booked [{:outcome "failed" :credits 4} {:outcome "ok" :credits 4}]}
                     {:unreadable unreadable :silent silent :booked (booked bench)})))

(defflow a-result-that-is-refused-after-it-was-paid-keeps-its-cost-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "an error page still costs what the provider charged"
             [bench (flow/get-state identity)
              refused
              (flow/invoke #(spend! bench
                                    (fn [_] (throw (ex-info "An error page" {:reason :page-error :status 404})))))]
             (match? {:refused {:refusal {:reason :page-error :status 404}}
                      :booked [{:outcome "failed" :credits 2}]}
                     {:refused refused :booked (booked bench)})))

(defflow a-file-trouble-after-paying-keeps-the-real-cost-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "the trouble itself is passed on"
             [bench (flow/get-state identity)
              trouble (flow/invoke #(try
                                      (spend! bench (fn [_] (throw (IOException. "disk full"))))
                                      (catch IOException trouble (ex-message trouble))))]
             (match? {:trouble "disk full" :booked [{:outcome "failed" :credits 2}]}
                     {:trouble trouble :booked (booked bench)})))

(defflow without-a-key-nothing-is-asked-or-booked-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "a key command that fails, prints nothing or does not exist"
             [bench (flow/get-state identity)
              refusals (flow/invoke #(mapv (fn [command]
                                             (spend! (assoc-in bench [:settings :api-key-command] command)))
                                           [["false"] ["true"] ["no-such-program-here"]]))]
             (match? {:refusals [{:refusal {:reason :api-key-unavailable}} {:refusal {:reason :api-key-unavailable}}
                                 {:refusal {:reason :api-key-unavailable}}]
                      :paths []
                      :booked []}
                     {:refusals refusals :paths (paths bench) :booked (booked bench)})))

(defflow without-a-floor-the-provider-decides-when-the-credits-are-gone-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "the balance is never asked for, and an empty one is a refusal that costs nothing"
             [bench (flow/get-state #(assoc-in % [:settings :budget :credit-floor] nil))
              allowed (flow/invoke #(spend! bench))
              refused (flow/invoke #(do (swap! (:answers (:provider bench)) assoc "/v2/search"
                                               {:status 402 :body {:success false :error "Insufficient credits"}})
                                        (spend! bench)))]
             (match? {:allowed {:text "12345678"}
                      :refused {:refusal {:reason :provider-refused :status 402}}
                      :paths ["/v2/search" "/v2/search"]
                      :booked [{:outcome "ok" :credits 2} {:outcome "failed" :credits 0}]}
                     {:allowed allowed :refused refused :paths (paths bench) :booked (booked bench)})))

(defn- too-many
  "What the provider answers past its rate limit, with the seconds to wait when it names them."
  [seconds]
  {:status 429 :headers (if seconds {"Retry-After" seconds} {}) :body {:success false :error "Rate limit exceeded"}})

(defflow a-short-rate-limit-is-waited-for-once-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "the call is made again after the named wait, and booked as one call"
             [bench (flow/get-state identity)
              outcome (flow/invoke #(do (swap! (:answers (:provider bench)) update "/v2/search"
                                               (fn [found] [(too-many "30") found (too-many "0") found]))
                                        (spend! bench)
                                        (spend! bench)))]
             (match? {:outcome {:text "12345678"}
                      :waits [30000 0]
                      :paths [fake/balance-path "/v2/search" "/v2/search" "/v2/search" "/v2/search"]
                      :booked [{:outcome "ok" :credits 2} {:outcome "ok" :credits 2}]}
                     {:outcome outcome :waits @(:waits bench) :paths (paths bench) :booked (booked bench)})))

(defflow a-long-or-repeated-rate-limit-is-a-refusal-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "too long a wait, none named, one beyond counting, and a second limit after waiting"
             [bench (flow/get-state identity)
              refusals (flow/invoke #(mapv (fn [answers]
                                             (swap! (:answers (:provider bench)) assoc "/v2/search" answers)
                                             (spend! bench))
                                           [(too-many "31") (too-many nil) (too-many "9223372036854775807")
                                            [(too-many "5") (too-many "6")]]))]
             (match? {:refusals [{:refusal {:reason :rate-limited :retry-after-seconds 31}}
                                 {:refusal {:reason :rate-limited :retry-after-seconds nil}}
                                 {:refusal {:reason :rate-limited :retry-after-seconds 9223372036854775807}}
                                 {:refusal {:reason :rate-limited :retry-after-seconds 6}}]
                      :waits [5000]
                      :credits [0 0 0 0]}
                     {:refusals refusals :waits @(:waits bench) :credits (mapv :credits (booked bench))})))

(defflow the-key-goes-to-the-configured-provider-only-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "an answer that points elsewhere is refused and not followed"
             [bench (flow/get-state identity)
              outcome (flow/invoke
                       #(let [elsewhere (fake/start!)]
                          (try
                            (swap! (:answers elsewhere) assoc "/v2/search"
                                   {:status 200 :body {:success true :creditsUsed 2}})
                            (swap! (:answers (:provider bench)) assoc "/v2/search"
                                   {:status 307 :headers {"Location" (str (:api-url elsewhere) "/search")} :body {}})
                            {:answer (spend! bench) :asked-elsewhere @(:requests elsewhere)}
                            (finally ((:stop! elsewhere))))))]
             (match? {:answer {:refusal {:reason :provider-refused :status 307}} :asked-elsewhere []} outcome)))
