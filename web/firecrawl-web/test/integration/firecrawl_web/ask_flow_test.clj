(ns firecrawl-web.ask-flow-test
  (:require [clojure.string :as str]
            [firecrawl-web.workbench :refer [answer-with! asked-bodies booked clear-workbench! hours-pass! page-answer
                                             web! workbench!]]
            [state-flow.api :as flow :refer [defflow match?]]))

(def ^:private guide "# Tea\n\nA drink.\n\n## Brewing\n\nBoil the water.\n\n## Storing\n\nKeep the leaves dry.")

(defn- document
  "One page of a batch as the provider gives it."
  [url text status]
  {:markdown text :metadata {:sourceURL url :statusCode status :title "Page"}})

(defn- batch-status
  "What the provider answers about a batch."
  [status credits documents & {:as more}]
  {:status 200 :body (merge {:success true :status status :creditsUsed credits :data documents} more)})

(defn- small-manual!
  "Script a manual of three pages, of which one is missing."
  [bench]
  (answer-with! bench "/v2/map" {:status 200 :body {:success true :links [{:url "https://a.example/docs/brew"}
                                                                          {:url "https://a.example/docs/gone"}]}})
  (answer-with! bench "/v2/batch/scrape" {:status 200 :body {:success true :id "batch-1"}})
  (answer-with! bench "/v2/batch/scrape/batch-1"
                [(batch-status "scraping" 1 [])
                 (batch-status "completed" 2 [(document "https://a.example/docs" "# Docs\n\nWelcome." 200)]
                               :next (str (get-in bench [:settings :api-url]) "/batch/scrape/batch-1?skip=1"))])
  (answer-with! bench "/v2/batch/scrape/batch-1?skip=1"
                (batch-status "completed" 2 [(document "https://a.example/docs/brew" guide 200)
                                             (document "https://a.example/docs/gone" "Not found" 404)])))

(defn- outcomes
  "The command, outcome and cost of each call in the ledger."
  [bench]
  (mapv (juxt :command :outcome :credits) (booked bench)))

(defflow a-question-pays-for-its-page-once-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "even a short page is kept, and only the passages about the question come back"
             [bench (flow/get-state identity)
              answers (flow/invoke #(do (answer-with! bench "/v2/scrape" (page-answer guide))
                                        (mapv (fn [question]
                                                (web! bench ["ask" "https://a.example/" "--about" question]))
                                              ["how to boil water" "dry leaves" "coffee"])))]
             (match? {:headings [["## Brewing"] ["## Storing"] []]
                      :missing [[] [] ["coffee"]]
                      :shown true
                      :told true
                      :asked 1
                      :booked [["ask" "ok" 1] ["ask" "cached" 0] ["ask" "cached" 0]]}
                     {:headings (mapv #(mapv :heading (:passages %)) answers)
                      :missing (mapv :missing answers)
                      :shown (str/includes? (:text (first answers)) "Line 5:\n## Brewing\n\nBoil the water.")
                      :told (str/includes? (:text (peek answers)) "Not found in the text: coffee")
                      :asked (count (asked-bodies bench "/v2/scrape"))
                      :booked (outcomes bench)})))

(defflow the-provider-can-pick-the-passages-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "asked for by name, at the price of five credits"
             [bench (flow/get-state identity)
              answer (flow/invoke #(do (answer-with! bench "/v2/scrape"
                                                     {:status 200 :body {:success true
                                                                         :data {:highlights "Boil it."
                                                                                :metadata
                                                                                {:statusCode 200 :creditsUsed 5}}}})
                                       (web! bench ["ask" "https://a.example/" "--about" "water" "--remote"])))]
             (match? {:text #(str/ends-with? % "Boil it.")
                      :formats [[{:type "highlights" :query "water" :maxCharacters 2000}]]
                      :booked [["ask" "ok" 5]]}
                     {:text (:text answer)
                      :formats (mapv :formats (asked-bodies bench "/v2/scrape"))
                      :booked (outcomes bench)})))

(defflow a-manual-is-saved-once-and-questioned-for-nothing-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "its pages become one text; the whole manual or one of its pages can be asked"
             [bench (flow/get-state identity)
              answers (flow/invoke
                       #(do (small-manual! bench)
                            {:saved (web! bench ["manual" "https://a.example/docs/"])
                             :again (web! bench ["manual" "https://a.example/docs"])
                             :whole (web! bench ["ask" "https://a.example/docs" "--about" "boil water"])
                             :page (web! bench ["ask" "https://a.example/docs/brew" "--about" "dry leaves"])}))]
             (match? {:manual {:pages 2 :skipped 1 :url "https://a.example/docs"}
                      :again {:age-seconds 0}
                      :passages [[{:source "https://a.example/docs/brew" :heading "## Brewing"}]
                                 [{:source "https://a.example/docs/brew" :heading "## Storing"}]]
                      :urls [["https://a.example/docs" "https://a.example/docs/brew" "https://a.example/docs/gone"]]
                      :at-once [2]
                      :pages-read 0
                      :title "Saved manual"
                      :booked
                      [["manual" "ok" 1] ["manual" "ok" 2] ["manual" "cached" 0] ["ask" "cached" 0] ["ask" "cached" 0]]}
                     {:manual (get-in answers [:saved :manual])
                      :again (get-in answers [:again :saved])
                      :passages (mapv #(get-in answers [% :passages]) [:whole :page])
                      :urls (mapv :urls (asked-bodies bench "/v2/batch/scrape"))
                      :at-once (mapv :maxConcurrency (asked-bodies bench "/v2/batch/scrape"))
                      :pages-read (count (asked-bodies bench "/v2/scrape"))
                      :title (get-in answers [:whole :title])
                      :booked (outcomes bench)})))

(defflow a-complete-text-spares-the-single-pages-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "a site that publishes one is saved for one credit, and searches of that site use it"
             [bench (flow/get-state identity)
              answers (flow/invoke
                       #(do (answer-with! bench "/v2/scrape"
                                          (assoc-in (page-answer guide) [:body :data :metadata :contentType]
                                                    "text/plain; charset=utf-8"))
                            {:saved (web! bench ["manual" "https://a.example"])
                             :found (web! bench ["search" "site:a.example boil water"])
                             :elsewhere (web! bench ["search" "boil water"])
                             :unknown (web! bench ["search" "coffee water" "--site" "a.example"])}))]
             (match? {:asked ["https://a.example/llms-full.txt"]
                      :manual {:pages 1 :skipped 0}
                      :hosts ["a.example" "a.example" nil nil]
                      :note "From the saved manual of https://a.example; --fresh searches the web."
                      :found [{:title "Brewing" :url "https://a.example"}]
                      :searches 2
                      :booked [["manual" "ok" 1] ["search" "cached" 0] ["search" "ok" 2] ["search" "ok" 2]]}
                     {:asked (mapv :url (asked-bodies bench "/v2/scrape"))
                      :manual (get-in answers [:saved :manual])
                      :hosts (mapv :host (booked bench))
                      :note (get-in answers [:found :note])
                      :found (get-in answers [:found :results])
                      :searches (count (asked-bodies bench "/v2/search"))
                      :booked (outcomes bench)})))

(defflow a-manual-of-one-page-is-just-read-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "after a web page came instead of the complete text"
             [bench (flow/get-state identity)
              saved (flow/invoke #(do (answer-with! bench "/v2/scrape" (assoc-in (page-answer guide)
                                                                                 [:body :data :metadata :contentType]
                                                                                 "text/html"))
                                      (answer-with! bench "/v2/map" {:status 200 :body {:success true :links []}})
                                      (web! bench ["manual" "https://a.example/"])))]
             (match? {:manual {:pages 1 :skipped 0}
                      :asked ["https://a.example/llms-full.txt" "https://a.example"]
                      :most-pages [1 1]
                      :booked [["manual" "failed" 1] ["manual" "ok" 1] ["manual" "ok" 1]]}
                     {:manual (:manual saved)
                      :asked (mapv :url (asked-bodies bench "/v2/scrape"))
                      :most-pages (mapv #(get-in % [:parsers 0 :maxPages]) (asked-bodies bench "/v2/scrape"))
                      :booked (outcomes bench)})))

(defflow a-large-manual-waits-for-a-yes-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "the refusal names its price, and a higher limit lets it through"
             [bench (flow/get-state #(assoc-in % [:settings :manual :max-credits] 2))
              answers (flow/invoke #(do (small-manual! bench)
                                        [(web! bench ["manual" "https://a.example/docs"])
                                         (web! bench ["manual" "https://a.example/docs" "--max-pages" "3"])]))]
             (match? [{:refusal {:reason :manual-too-large :pages 3 :limit 2}} {:manual {:pages 2}}] answers)))

(defflow a-manual-that-goes-wrong-stays-counted-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "one that never ends is cancelled; a next page elsewhere never gets the key; a failed status is a refusal"
             [bench (flow/get-state #(assoc-in % [:settings :manual :max-wait-ms] 10000))
              refusals (flow/invoke
                        #(do (small-manual! bench)
                             (mapv (fn [status]
                                     (answer-with! bench "/v2/batch/scrape/batch-1" status)
                                     (get-in (web! bench ["manual" "https://a.example/docs"]) [:refusal :reason]))
                                   [(batch-status "scraping" 1 [])
                                    (batch-status "completed" 2 [] :next
                                                  "https://evil.example/v2/batch/scrape/batch-1?skip=1")
                                    (batch-status "failed" 0 [])])))]
             (match? {:refusals [:manual-not-finished :unexpected-answer :manual-not-finished]
                      :cancelled 2
                      :times-followed 4
                      :booked [["manual" "ok" 1] ["manual" "failed" 3] ["manual" "ok" 1] ["manual" "failed" 3]
                               ["manual" "ok" 1] ["manual" "failed" 3]]}
                     {:refusals refusals
                      :cancelled (count (filter (comp #{"DELETE"} :method) @(:requests (:provider bench))))
                      :times-followed (count (filter #(= ["GET" "/v2/batch/scrape/batch-1"] ((juxt :method :path) %))
                                                     @(:requests (:provider bench))))
                      :booked (outcomes bench)})))

(defflow a-batch-is-stopped-before-its-places-are-given-back-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "when the provider refuses to say how it is doing, and when slow answers use up the time"
             [{{:keys [requests]} :provider :as bench} (flow/get-state identity)
              refusals (flow/invoke
                        #(let [reason (fn [status]
                                        (answer-with! bench "/v2/batch/scrape/batch-1" status)
                                        (get-in (web! bench ["manual" "https://a.example/docs"]) [:refusal :reason]))]
                           (small-manual! bench)
                           [(reason {:status 500 :body {:success false}})
                            (do (add-watch requests :slow-answers
                                           (fn [_ _ _ asked]
                                             (when (= "GET" (:method (peek asked)))
                                               (hours-pass! bench 1))))
                                (reason (batch-status "scraping" 1 [])))]))]
             (match? {:refusals [:provider-refused :manual-not-finished] :steps ["GET" "DELETE" "GET" "DELETE"]}
                     {:refusals refusals
                      :steps (into [] (comp (filter (comp #{"/v2/batch/scrape/batch-1"} :path)) (map :method))
                                   @requests)})))

(defflow a-manual-needs-a-place-to-be-kept-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "without a cache nothing is paid for"
             [bench (flow/get-state identity)
              refusals (flow/invoke #(mapv (fn [change]
                                             (web! (update-in bench [:settings :cache] merge change)
                                                   ["manual" "https://a.example/docs"]))
                                           [{:enabled false} {:ttl-hours {:page 24 :search 1 :manual 0}}]))]
             (match? {:refusals [{:refusal {:reason :cache-off}} {:refusal {:reason :cache-off}}] :requests []}
                     {:refusals refusals :requests @(:requests (:provider bench))})))

(defflow an-expired-manual-no-longer-answers-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "the page itself is read instead, and a fresh question skips the manual too"
             [bench (flow/get-state identity)
              _ (flow/invoke #(do (small-manual! bench)
                                  (answer-with! bench "/v2/scrape" (page-answer guide))
                                  (web! bench ["manual" "https://a.example/docs"])
                                  (web! bench ["ask" "https://a.example/docs/brew" "--about" "water" "--fresh"])
                                  (hours-pass! bench 720)
                                  (web! bench ["ask" "https://a.example/docs/brew" "--about" "water"])))]
             (match? 2 (count (asked-bodies bench "/v2/scrape")))))

(defflow a-short-trouble-while-waiting-does-not-lose-a-manual-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "a rate limit is waited out, and a refusal ends the wait"
             [bench (flow/get-state identity)
              answers (flow/invoke
                       #(do (small-manual! bench)
                            (swap! (:answers (:provider bench)) update "/v2/batch/scrape/batch-1"
                                   (fn [answers] (into [{:status 429 :body {:success false}}] answers)))
                            [(web! bench ["manual" "https://a.example/docs"])
                             (do (answer-with! bench "/v2/batch/scrape/batch-1" {:status 500 :body {:success false}})
                                 (web! bench ["manual" "https://a.example/docs" "--fresh"]))]))]
             (match? [{:manual {:pages 2}} {:refusal {:reason :provider-refused :status 500}}] answers)))

(defflow every-step-of-a-manual-counts-against-the-limit-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "looking for a complete text, listing the pages and reading the only one need a credit each"
             [bench (flow/get-state identity)
              refusals (flow/invoke
                        #(do (answer-with! bench "/v2/scrape" (assoc-in (page-answer guide)
                                                                        [:body :data :metadata :contentType]
                                                                        "text/html"))
                             (answer-with! bench "/v2/map" {:status 200 :body {:success true :links []}})
                             (mapv (fn [limit]
                                     (-> bench
                                         (assoc-in [:settings :budget :max-credits-per-month] limit)
                                         (web! ["manual" "https://a.example/"])
                                         :refusal))
                                   [0 1 3])))]
             (match? {:refusals [{:reason :monthly-limit :used 0 :needed 1} {:reason :monthly-limit :used 1 :needed 1}
                                 {:reason :monthly-limit :used 3 :needed 1}]
                      :booked [["manual" "failed" 1] ["manual" "failed" 1] ["manual" "ok" 1]]}
                     {:refusals refusals :booked (outcomes bench)})))

(defflow a-manual-is-read-from-the-country-asked-for-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "the first configured one, unless another is named"
             [bench (flow/get-state identity)
              _ (flow/invoke #(do (small-manual! bench)
                                  (web! bench ["manual" "https://a.example/docs"])
                                  (small-manual! bench)
                                  (web! bench ["manual" "https://a.example/docs" "--fresh" "--country" "JP"])))]
             (match? ["US" "JP"] (mapv #(get-in % [:location :country]) (asked-bodies bench "/v2/batch/scrape")))))

(defflow a-narrowed-search-is-not-answered-by-a-manual-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "a date, a category, a second site or a fresh search go to the provider"
             [bench (flow/get-state identity)
              _ (flow/invoke #(do (answer-with! bench "/v2/scrape" (assoc-in (page-answer guide)
                                                                             [:body :data :metadata :contentType]
                                                                             "text/plain"))
                                  (web! bench ["manual" "https://a.example"])
                                  (doseq [narrower
                                          [["--since" "2026-01-01"] ["--until" "2026-01-01"] ["--category" "gov"]
                                           ["--site" "b.example"] ["--fresh"]]]
                                    (web! bench (into ["search" "boil water" "--site" "a.example"] narrower)))))]
             (match? 5 (count (asked-bodies bench "/v2/search")))))

(defflow pages-that-lead-to-an-excluded-site-stay-out-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "of the passages the provider picks, and of a manual"
             [bench (flow/get-state identity)
              answers (flow/invoke
                       #(let [led-away (fn [answer]
                                         (assoc-in answer [:body :data :metadata :url] "https://www.market.example/x"))]
                          (answer-with! bench "/v2/scrape" (led-away {:status 200
                                                                      :body {:data {:highlights "Boil it."
                                                                                    :metadata {:creditsUsed 5}}}}))
                          (let [picked (web! bench ["ask" "https://a.example/" "--about" "water" "--remote"])]
                            (answer-with! bench "/v2/scrape" (led-away (page-answer guide)))
                            (answer-with! bench "/v2/map" {:status 200 :body {:success true :links []}})
                            [picked (web! bench ["manual" "https://a.example/docs"])
                             (do (answer-with! bench "/v2/scrape"
                                               (assoc-in (led-away (page-answer guide))
                                                         [:body :data :metadata :contentType] "text/plain"))
                                 (web! bench ["manual" "https://a.example/"]))
                             (:copies (web! bench ["cache" "list"]))])))]
             (match? [{:refusal {:reason :excluded-site}} {:refusal {:reason :empty-page}}
                      {:refusal {:reason :empty-page}} []]
                     answers)))

(defflow a-manual-from-another-country-is-another-manual-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "a country asked for never gets the copy of another; without one, any copy will do"
             [bench (flow/get-state identity)
              titles (flow/invoke
                      #(do (small-manual! bench)
                           (web! bench ["manual" "https://a.example/docs"])
                           (small-manual! bench)
                           (web! bench ["manual" "https://a.example/docs" "--country" "JP"])
                           (web! bench ["manual" "https://a.example/docs" "--country" "JP"])
                           (mapv (fn [country]
                                   (:title (web! bench
                                                 (into ["ask" "https://a.example/docs" "--about" "water"] country))))
                                 [[] ["--country" "JP"] ["--country" "BR"]])))]
             (match? {:titles ["Saved manual" "Saved manual" "Guide"] :read-from ["US" "JP"]}
                     {:titles titles
                      :read-from (mapv #(get-in % [:location :country]) (asked-bodies bench "/v2/batch/scrape"))})))
