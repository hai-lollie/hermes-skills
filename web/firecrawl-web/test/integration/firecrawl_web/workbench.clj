(ns firecrawl-web.workbench
  (:require [babashka.fs :as fs]
            [firecrawl-web.fake-provider :as fake]
            [firecrawl-web.plugin.cli :as cli]
            [firecrawl-web.plugin.ledger :as ledger])
  (:import [java.net InetAddress]
           [java.time Instant]))

(def noon (Instant/parse "2026-03-15T12:00:00Z"))

(defn page-answer
  "What the provider answers for a page with some text."
  [text]
  {:status 200 :body {:success true :data {:markdown text :metadata {:title "Guide" :statusCode 200 :creditsUsed 1}}}})

(def tea-results
  "What the provider answers for a search about tea."
  {:status 200 :body {:success true :creditsUsed 2
                      :data {:web [{:title "Tea" :url "https://a.example/" :description "Boil water."}]}}})

(defn workbench!
  "The public config with a local file beside it that points at a stand-in provider, and a clock."
  []
  (let [folder (fs/create-temp-dir {:prefix "firecrawl-web-command"})
        provider (fake/start!)]
    (swap! (:answers provider) assoc "/v2/search" tea-results "/v2/scrape" (page-answer "Boil water."))
    (fs/copy "config.edn" (fs/path folder "config.edn"))
    (spit (str (fs/path folder "config.local.edn"))
          (pr-str {:api-url (:api-url provider)
                   :api-key-command ["echo" "synthetic-key-0000"]
                   :excluded-sites ["market.example"]
                   :region {:read ["US" "BR"]}
                   :cache {:dir (str (fs/path folder "cache"))}
                   :budget {:timezone "UTC" :ledger (str (fs/path folder "usage.sqlite"))}}))
    {:folder folder
     :provider provider
     :clock (atom noon)
     :waits (atom [])
     :settings (cli/load-settings! (str (fs/path folder "config.edn")))}))

(defn clear-workbench!
  "Stop the provider and delete the test's folder."
  [{:keys [folder provider]}]
  ((:stop! provider))
  (fs/delete-tree folder))

(defn web!
  "Run one command; return its outcome, or the data of its refusal."
  ([bench command-line] (web! bench {} command-line))
  ([{:keys [settings clock waits]} address-of command-line]
   (try
     (cli/command! settings
                   {:now! #(deref clock)
                    :sleep! #(do (swap! waits conj %)
                                 (swap! clock (fn [^Instant at] (.plusMillis at %))))
                    :addresses-of! (fn [host] [(InetAddress/getByName (get address-of host "192.0.2.1"))])}
                   command-line)
     (catch clojure.lang.ExceptionInfo refusal
       {:refusal (ex-data refusal)}))))

(defn answer-with!
  "Script what the provider answers on one path from now on."
  [{:keys [provider]} path answer]
  (swap! (:answers provider) assoc path answer))

(defn hours-pass!
  "Move the workbench's clock."
  [{:keys [clock]} hours]
  (swap! clock #(.plusSeconds ^Instant % (* 3600 hours))))

(defn asked-bodies
  "The bodies sent to one address of the provider."
  [{:keys [provider]} path]
  (into [] (comp (filter #(= path (:path %))) (map :body)) @(:requests provider)))

(defn booked
  "The calls in the ledger."
  [{:keys [settings clock]}]
  (ledger/calls-of-month! (:budget settings) @clock))
