(ns firecrawl-web.command-flow-test
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [firecrawl-web.logic.report :as report]
            [firecrawl-web.plugin.cli :as cli]
            [firecrawl-web.workbench :refer [asked-bodies booked clear-workbench! web! workbench!]]
            [state-flow.api :as flow :refer [defflow match?]]))

(defflow a-search-returns-short-text-and-is-booked-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "the default search asks for five short results in the configured country"
             [bench (flow/get-state identity)
              outcome (flow/invoke #(web! bench ["search" "how to brew tea"]))]
             (match? {:outcome {:text (str report/untrusted-note "\n\n1. Tea\nhttps://a.example/\nBoil water.")
                                :results [{:title "Tea" :url "https://a.example/" :passage "Boil water."}]}
                      :asked [{:query "how to brew tea" :limit 5 :country "US" :highlights {:maxCharacters 400}}]
                      :booked [{:command "search" :host nil :country "US" :outcome "ok" :credits 2}]}
                     {:outcome outcome :asked (asked-bodies bench "/v2/search") :booked (booked bench)})))

(defflow a-narrowed-search-passes-its-options-on-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "country, dates, sites and categories reach the provider; nothing found is said plainly"
             [bench (flow/get-state identity)
              outcome (flow/invoke #(do (swap! (:answers (:provider bench)) assoc "/v2/search"
                                               {:status 200 :body {:success true :creditsUsed 2 :data {:web []}}})
                                        (web! bench
                                              ["search" "tea" "--limit" "20" "--country" "jp" "--since" "2026-01-01"
                                               "--site" "a.example" "--category" "gov"])))]
             (match? {:outcome {:text "No results." :results []}
                      :asked [{:limit 20 :country "JP" :date {:from "2026-01-01"} :includeDomains ["a.example"]
                               :categories ["gov"]}]}
                     {:outcome outcome :asked (asked-bodies bench "/v2/search")})))

(defflow a-page-is-read-as-text-and-booked-by-site-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "title, address and text come back; the ledger keeps the site and not the address"
             [bench (flow/get-state identity)
              outcome (flow/invoke #(web! bench ["read" "https://WWW.a.example/guide?page=2" "--via" "web_extract"]))]
             (match? {:outcome
                      {:text
                       (str report/untrusted-note "\n\n# Guide\nhttps://WWW.a.example/guide?page=2\n\nBoil water.")
                       :page {:title "Guide" :text "Boil water."}}
                      :asked [{:url "https://WWW.a.example/guide?page=2" :location {:country "US"}
                               :parsers [{:type "pdf" :maxPages 20}]}]
                      :booked [{:command "read" :host "www.a.example" :country "US" :credits 1}]}
                     {:outcome outcome :asked (asked-bodies bench "/v2/scrape") :booked (booked bench)})))

(defflow an-excluded-site-is-never-asked-for-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "a store, a local address, and a public name that leads to a local or VPN address"
             [bench (flow/get-state identity)
              refusals (flow/invoke #(mapv (fn [address]
                                             (web! bench
                                                   {"inside.example" "10.0.0.7" "vpn.example" ; public-scan: allow
                                                    "100.64.0.7"} ; public-scan: allow
                                                   ["read" address]))
                                           ["https://market.example/tea" "http://localhost:8080/"
                                            "https://inside.example/"
                                            "https://vpn.example/" "https://a.example/?token=abc"]))]
             (match? {:groups [:configured-site :this-machine :local-network :vpn :carries-secret]
                      :reasons #{:excluded-site}
                      :requests []
                      :booked []}
                     {:groups (mapv #(get-in % [:refusal :group]) refusals)
                      :reasons (set (map #(get-in % [:refusal :reason]) refusals))
                      :requests @(:requests (:provider bench))
                      :booked (booked bench)})))

(defflow a-page-that-one-country-cannot-open-is-tried-from-the-next-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "both tries are booked, and a country asked for by name is the only one tried"
             [bench (flow/get-state identity)
              outcomes (flow/invoke #(do (swap! (:answers (:provider bench)) assoc "/v2/scrape"
                                                {:status 500 :body {:success false :error "All engines failed"}})
                                         [(web! bench ["read" "https://a.example/"])
                                          (web! bench ["read" "https://a.example/" "--country" "JP"])]))]
             (match? {:outcomes [{:refusal {:reason :provider-refused :status 500}}
                                 {:refusal {:reason :provider-refused :status 500}}]
                      :countries ["US" "BR" "JP"]
                      :booked
                      [{:outcome "failed" :credits 0} {:outcome "failed" :credits 0} {:outcome "failed" :credits 0}]}
                     {:outcomes outcomes
                      :countries (mapv #(get-in % [:location :country]) (asked-bodies bench "/v2/scrape"))
                      :booked (booked bench)})))

(defflow a-missing-page-is-not-paid-for-twice-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "not found is the same from every country"
             [bench (flow/get-state identity)
              outcome (flow/invoke #(do (swap! (:answers (:provider bench)) assoc-in
                                               ["/v2/scrape" :body :data :metadata :statusCode] 404)
                                        (web! bench ["read" "https://a.example/"])))]
             (match? {:outcome {:refusal {:reason :page-error :status 404}} :tries 1}
                     {:outcome outcome :tries (count (asked-bodies bench "/v2/scrape"))})))

(defflow credits-and-usage-are-reported-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "after one search"
             [bench (flow/get-state identity)
              outcomes (flow/invoke #(do (web! bench ["search" "tea"])
                                         (mapv (fn [command-line] (web! bench command-line))
                                               [["credits"] ["usage"] ["usage" "--month" "2026-02" "--by" "day"]])))]
             (match? [{:remaining 3000 :plan 1000 :monthly-limit 800 :used-this-month 2 :left-this-month 798
                       :text
                       (str "Balance: 3000 credits (plan 1000, period ends 2026-03-20)\n"
                            "This month: 2 of 800 used, 798 left\n"
                            "Pages at once: 4 for the account, 3 for this skill, 1 being read now")
                       :parallel {:account 4 :skill 3 :active 1}}
                      {:month "2026-03" :total {:calls 1 :credits 2} :groups [{:group "search" :calls 1}]}
                      {:month "2026-02" :total {:calls 0} :groups []}]
                     outcomes)))

(defflow the-command-runs-in-babashka-from-anywhere-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "a search as text, a search as data, and a refusal on the error stream"
             [{:keys [folder]} (flow/get-state identity)
              runs (flow/invoke
                    #(do (fs/copy "bb.edn" (fs/path folder "bb.edn"))
                         (fs/create-sym-link (fs/path folder "src") (fs/absolutize "src"))
                         (mapv (fn [arguments]
                                 (select-keys (deref (process/process {:cmd
                                                                       (into ["bb" "--config"
                                                                              (str (fs/path folder "bb.edn"))
                                                                              "web"] arguments)
                                                                       :dir "/" :out :string :err :string})
                                                     60000 nil)
                                              [:exit :out :err]))
                               [["search" "tea"] ["search" "tea" "--edn"] ["read" "http://localhost/"]
                                ["search" "--json" "--" "tea"] ["read" "http://localhost/" "--json"]])))]
             (match? {:exits [0 0 1 0 1]
                      :text true
                      :data {:results [{:title "Tea"}]}
                      :refused {:refused :excluded-site :group :this-machine}
                      :json {"results" [{"title" "Tea"}] "text" string? "note" "Saved copy, less than an hour old."}
                      :json-refused {"refused" "excluded-site" "group" "this-machine"}}
                     {:exits (mapv :exit runs)
                      :text (str/includes? (:out (first runs)) "1. Tea\nhttps://a.example/")
                      :data (edn/read-string (:out (second runs)))
                      :refused (edn/read-string (:err (nth runs 2)))
                      :json (json/read-str (:out (nth runs 3)))
                      :json-refused (json/read-str (:err (peek runs)))})))

(defflow the-shipped-ledger-lives-in-the-users-hermes-home-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "with HERMES_HOME set, and without it in the .hermes folder of the user's home"
             [{:keys [folder provider]} (flow/get-state identity)
              ledgers (flow/invoke
                       #(do (spit (str (fs/path folder "config.local.edn"))
                                  (pr-str {:api-url (:api-url provider) :api-key-command ["echo" "synthetic-key-0000"]
                                           :budget {:timezone "UTC"}}))
                            (mapv (fn [environment]
                                    (deref (process/process {:cmd
                                                             ["bb" (str "-Duser.home=" folder "/house") "-cp"
                                                              (str (fs/absolutize "src")) "-e"
                                                              (str "(require '[firecrawl-web.plugin.cli :as cli])"
                                                                   "(print (get-in (cli/load-settings! \"" folder
                                                                   "/config.edn\")"
                                                                   " [:budget :ledger]))")]
                                                             :env (merge {"PATH" (System/getenv "PATH")} environment)
                                                             :out :string :err :string})
                                           60000 nil))
                                  [{"HERMES_HOME" (str folder "/other")} {} {"HERMES_HOME" ""}])))]
             (match? [(str folder "/other/local/firecrawl-web/usage.sqlite")
                      (str folder "/house/.hermes/local/firecrawl-web/usage.sqlite")
                      (str folder "/house/.hermes/local/firecrawl-web/usage.sqlite")]
                     (mapv :out ledgers))))

(defflow a-page-that-leads-to-an-excluded-site-is-not-shown-or-kept-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "the redirect is known only after the read, so its cost stays"
             [bench (flow/get-state identity)
              answers (flow/invoke #(do (swap! (:answers (:provider bench)) assoc-in
                                               ["/v2/scrape" :body :data :metadata :url]
                                               "https://www.market.example/tea")
                                        [(web! bench ["ask" "https://a.example/" "--about" "water"])
                                         (:copies (web! bench ["cache" "list"]))]))]
             (match? {:answers [{:refusal {:reason :excluded-site :group :configured-site}} []]
                      :booked [{:outcome "failed" :credits 1}]}
                     {:answers answers :booked (booked bench)})))

(defflow a-site-with-its-own-price-waits-for-a-yes-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "the refusal names the price; --costly reserves it; a manual of such a site is always refused"
             [bench (flow/get-state #(assoc-in % [:settings :budget :max-credits-per-month] 29))
              answers (flow/invoke #(mapv (fn [command-line] (web! bench command-line))
                                          [["read" "https://www.tiktok.com/@a/video/1"]
                                           ["read" "https://x.com/a" "--costly"]
                                           ["read" "https://www.tiktok.com/@a/video/1" "--costly"]
                                           ["manual" "https://x.com/a"]]))]
             (match? [{:refusal {:reason :costly-site :credits 30}} {:page {:title "Guide"}}
                      {:refusal {:reason :monthly-limit :needed 30}} {:refusal {:reason :costly-site :credits 5}}]
                     answers)))

(defflow settings-that-cannot-be-read-are-refused-by-file-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "a half-written local file, and one that holds no settings"
             [{:keys [folder]} (flow/get-state identity)
              refusals (flow/invoke #(mapv (fn [text]
                                             (spit (str (fs/path folder "config.local.edn")) text)
                                             (try
                                               (cli/load-settings! (str (fs/path folder "config.edn")))
                                               (catch clojure.lang.ExceptionInfo refusal (ex-data refusal))))
                                           ["{:budget" "[1 2]"]))]
             (match? (repeat 2 {:reason :unreadable-settings :file (str (fs/path folder "config.local.edn"))})
                     refusals)))

(defflow a-settings-file-that-is-a-folder-is-refused-too-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "by its name, like one that holds nonsense"
             [{:keys [folder]} (flow/get-state identity)
              refusal (flow/invoke #(let [local-file (fs/path folder "config.local.edn")]
                                      (fs/delete local-file)
                                      (fs/create-dir local-file)
                                      (try
                                        (cli/load-settings! (str (fs/path folder "config.edn")))
                                        (catch clojure.lang.ExceptionInfo refusal (ex-data refusal)))))]
             (match? {:reason :unreadable-settings :file (str (fs/path folder "config.local.edn"))} refusal)))

(defflow an-excluded-place-is-not-searched-for-either-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "as a site or an address among the words; leaving a site out is fine"
             [bench (flow/get-state identity)
              groups (flow/invoke
                      #(mapv (fn [command-line] (get-in (web! bench command-line) [:refusal :group]))
                             [["search" "tea" "--site" "www.market.example"] ["search" "tea site:market.example"]
                              ["search" "site:a.example site:printer.lan tea"]
                              ["search" "what is (https://a.example/?token=abc)?"]
                              ["library" "find" "read http://printer.lan/x"]
                              ["search" "tea -site:market.example"] ["search" "tea site:br https://a.example/"]]))]
             (match? {:groups [:configured-site :configured-site :local-name :carries-secret :local-name nil nil] :sent
                      2}
                     {:groups groups :sent (count (asked-bodies bench "/v2/search"))})))
