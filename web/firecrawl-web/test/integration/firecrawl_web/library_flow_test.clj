(ns firecrawl-web.library-flow-test
  (:require [clojure.string :as str]
            [firecrawl-web.workbench :refer
             [answer-with! asked-bodies booked clear-workbench! hours-pass! tea-results web!
              workbench!]]
            [state-flow.api :as flow :refer [defflow match?]]))

(defn- library-answer
  "What the provider answers for one library call."
  [credits entry]
  {:status 200 :body {:success true :data {:alexandria [entry] :creditsCost credits}}})

(defn- contract
  "What the provider tells about the tool a/papers with some price."
  [price]
  (library-answer 0 {:data {:items [{:id "a/papers" :description "Finds papers." :creditsCost price :perRecord false
                                     :options [{:name "query" :type "string" :required true}]}]}}))

(def ^:private papers
  "What the tool a/papers finds."
  {:data {:results [{:title "Tea" :pages nil}]}})

(defn- calls
  "The capability and options of every library call."
  [bench]
  (mapv #(get-in % [:alexandria :capability]) (asked-bodies bench "/v2/scrape")))

(defn- outcomes
  "The command, provider, outcome and cost of each call in the ledger."
  [bench]
  (mapv (juxt :command :host :outcome :credits) (booked bench)))

(defn- run-tool!
  "Run a/papers about tea."
  [bench & more]
  (web! bench (into ["library" "run" "a/papers" "--options" "{\"query\":\"tea\"}"] more)))

(defflow a-free-tool-runs-and-its-result-is-kept-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "the price is looked up first; the same inputs are answered from the copy for a day"
             [bench (flow/get-state identity)
              answers
              (flow/invoke #(do (answer-with! bench "/v2/scrape" [(contract 0) (library-answer 0 papers) (contract 0)
                                                                  (library-answer 0 papers)])
                                [(run-tool! bench) (run-tool! bench)
                                 (do (hours-pass! bench 24) (run-tool! bench))]))]
             (match? {:results (repeat 3 {"results" [{"title" "Tea"}]})
                      :shown true
                      :calls ["find-tools" "papers" "find-tools" "papers"]
                      :options {:query "tea"}
                      :booked [["library" "a" "ok" 0] ["library" "a" "cached" 0] ["library" "a" "ok" 0]]}
                     {:results (mapv :result answers)
                      :shown (str/includes? (:text (first answers)) "{\"results\":[{\"title\":\"Tea\"}]}")
                      :calls (calls bench)
                      :options (get-in (asked-bodies bench "/v2/scrape") [1 :alexandria :options])
                      :booked (outcomes bench)})))

(defflow a-tool-result-keeps-its-letters-and-has-a-readable-file-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "one line to show, and an indented file to read by line"
             [bench (flow/get-state identity)
              {:keys [text saved]} (flow/invoke #(do (answer-with! bench "/v2/scrape"
                                                                   [(contract 0)
                                                                    (library-answer 0
                                                                                    {:data
                                                                                     {:url "https://a.example/chá"}})])
                                                     (run-tool! bench)))]
             (match? {:shown true :file "{\n  \"url\": \"https://a.example/chá\"\n}"}
                     {:shown (str/ends-with? text "{\"url\":\"https://a.example/chá\"}")
                      :file (slurp (:file saved))})))

(defflow a-tool-with-a-price-needs-the-paid-mode-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "free mode refuses it unrun; paid mode runs it up to its limit, and the ledger has its real cost"
             [bench (flow/get-state identity)
              answers (flow/invoke
                       #(let [paid (assoc-in bench [:settings :alexandria :mode] :paid)]
                          (answer-with! bench "/v2/scrape"
                                        [(contract 5) (contract 6) (contract 5) (library-answer 4 papers)])
                          [(run-tool! bench) (run-tool! paid) (run-tool! paid)]))]
             (match? {:answers
                      [{:refusal {:reason :tool-not-free :price 5}}
                       {:refusal {:reason :tool-too-expensive :price 6 :limit 5}}
                       {:result {"results" [{"title" "Tea"}]}}]
                      :calls ["find-tools" "find-tools" "find-tools" "papers"]
                      :booked [["library" "a" "ok" 4]]}
                     {:answers answers :calls (calls bench) :booked (outcomes bench)})))

(defflow a-closed-library-is-never-asked-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "switched off, denied, or not a tool's name"
             [bench (flow/get-state identity)
              refusals (flow/invoke
                        #(let [off (assoc-in bench [:settings :alexandria :mode] :off)]
                           [(run-tool! off) (web! off ["library" "find" "tea"]) (web! off ["library" "show" "a/papers"])
                            (web! bench ["library" "run" "apollo/people/search"])
                            (web! bench ["library" "run" "papers"])]))]
             (match? {:reasons [:library-off :library-off :library-off :tool-denied :unknown-tool] :requests []}
                     {:reasons (mapv #(get-in % [:refusal :reason]) refusals) :requests
                      @(:requests (:provider bench))})))

(defflow an-excluded-address-is-no-input-for-a-tool-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "wherever it stands in the inputs"
             [bench (flow/get-state identity)
              refused (flow/invoke #(web! bench ["library" "run" "a/papers" "--options"
                                                 "{\"pages\":[{\"url\":\" HTTP://printer.lan/x\"}]}"]))]
             (match? {:refused {:refusal {:reason :excluded-site :group :local-name}} :requests []}
                     {:refused refused :requests @(:requests (:provider bench))})))

(defflow words-for-a-tool-may-not-name-an-excluded-place-either-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "in the middle of a text"
             [bench (flow/get-state identity)
              refused (flow/invoke #(web! bench ["library" "run" "a/papers" "--options"
                                                 "{\"query\":\"summarize https://a.example/?token=TEST\"}"]))]
             (match? {:refused {:refusal {:reason :excluded-site :group :carries-secret}} :requests []}
                     {:refused refused :requests @(:requests (:provider bench))})))

(defflow tools-are-found-and-shown-for-nothing-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "with their price and whether they may run"
             [bench (flow/get-state identity)
              answers (flow/invoke
                       #(do (answer-with! bench "/v2/search"
                                          {:status 200 :body
                                           {:success true :data {:tools [{:id "a/papers" :creditsCost 0}
                                                                         {:id "b/papers" :creditsCost
                                                                          5}]}}})
                            (answer-with! bench "/v2/scrape" (contract 0))
                            [(web! bench ["library" "find" "papers on tea" "--limit" "2"])
                             (web! bench ["library" "show" "a/papers"])]))]
             (match? {:tools [[["a/papers" nil] ["b/papers" :tool-not-free]] {:id "a/papers" :price 0}]
                      :asked [{:query "papers on tea" :sources ["alexandria"] :limit 2}]
                      :booked []}
                     {:tools [(mapv (juxt :id :barrier) (:tools (first answers))) (:tool (peek answers))]
                      :asked (asked-bodies bench "/v2/search")
                      :booked (booked bench)})))

(defflow a-search-suggests-tools-that-may-run-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "also from its copy, by the mode of the moment"
             [bench (flow/get-state identity)
              answers (flow/invoke
                       #(do (answer-with! bench "/v2/search"
                                          (assoc-in tea-results [:body :data :tools]
                                                    [{:id "b/papers" :creditsCost 5} {:id "a/papers" :creditsCost 0}]))
                            (mapv (fn [mode]
                                    (web! (assoc-in bench [:settings :alexandria :mode] mode) ["search" "tea"]))
                                  [:free :paid :off])))]
             (match? {:tools [["a/papers"] ["b/papers" "a/papers"] nil] :sources [["web" "alexandria"]]}
                     {:tools (mapv #(some->> (:tools %) (mapv :id)) answers)
                      :sources (mapv :sources (asked-bodies bench "/v2/search"))})))

(defflow papers-are-searched-by-name-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "and cost what the provider reports"
             [bench (flow/get-state identity)
              answer (flow/invoke #(do (answer-with! bench "/v2/search"
                                                     {:status 200 :body {:success true :creditsUsed 0
                                                                         :data
                                                                         {:papers [{:title "Tea" :abstract "Leaves."
                                                                                    :ids {:doi ["10.1/x"]}}]}}})
                                       (web! bench ["search" "tea" "--source" "papers"])))]
             (match? {:results [{:url "https://doi.org/10.1/x"}] :sources [["papers"]] :booked [["search" nil "ok" 0]]}
                     {:results (:results answer)
                      :sources (mapv :sources (asked-bodies bench "/v2/search"))
                      :booked (outcomes bench)})))

(defflow a-tool-that-does-not-run-says-why-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "wrong inputs keep the reported cost; terms are for the account's owner to accept"
             [bench (flow/get-state identity)
              refusals (flow/invoke
                        #(do (answer-with! bench "/v2/scrape"
                                           [(contract 0)
                                            (library-answer 0
                                                            {:error
                                                             {:code "invalid_option" :message "No such option."}})
                                            (contract 0) {:status 403 :body {:success false :error "Terms"
                                                                             :code "THIRD_PARTY_DATA_TERMS_REQUIRED"
                                                                             :requiresAction
                                                                             {:url "https://provider.example/terms"}}}])
                             [(run-tool! bench) (run-tool! bench)]))]
             (match? {:refusals [{:refusal {:reason :tool-error :code "invalid_option" :message "No such option."}}
                                 {:refusal {:reason :terms-required :url "https://provider.example/terms"}}]
                      :booked [["library" "a" "failed" 0] ["library" "a" "failed" 0]]}
                     {:refusals refusals :booked (outcomes bench)})))
