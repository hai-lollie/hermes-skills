(ns firecrawl-web.cache-flow-test
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.string :as str]
            [firecrawl-web.workbench :refer [answer-with! asked-bodies booked clear-workbench! hours-pass! page-answer
                                             web! workbench!]]
            [state-flow.api :as flow :refer [defflow match?]])
  (:import [java.io IOException]))

(def ^:private manual
  "A page long enough to be saved, with two headings."
  (str "# Guide\n\n" (apply str (repeat 2500 "Boil water. ")) "\n\n## Leaves\n\nAdd them."))

(defn- times-asked
  "How often the provider was asked on one path."
  [bench path]
  (count (asked-bodies bench path)))

(defn- outcomes
  "The outcome and cost of each call in the ledger."
  [bench]
  (mapv (juxt :command :outcome :credits) (booked bench)))

(defflow a-repeated-search-is-answered-from-its-copy-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "within the hour the copy answers, whatever the spacing; after it the provider is asked again"
             [bench (flow/get-state identity)
              answers (flow/invoke #(mapv (fn [[hours question]]
                                            (hours-pass! bench hours)
                                            (select-keys (web! bench ["search" question]) [:results :saved]))
                                          [[0 "brew tea"] [0 " Brew  TEA"] [1 "brew tea"]]))]
             (match? {:results [["Tea"] ["Tea"] ["Tea"]]
                      :ages [nil 0 nil]
                      :asked 2
                      :booked [["search" "ok" 2] ["search" "cached" 0] ["search" "ok" 2]]}
                     {:results (mapv #(mapv :title (:results %)) answers)
                      :ages (mapv #(get-in % [:saved :age-seconds]) answers)
                      :asked (times-asked bench "/v2/search")
                      :booked (outcomes bench)})))

(defflow a-long-page-is-saved-and-shown-as-an-outline-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "both reads name the same file, which holds the whole text for its owner alone"
             [bench (flow/get-state identity)
              [paid saved] (flow/invoke #(do (answer-with! bench "/v2/scrape" (page-answer manual))
                                             [(web! bench ["read" "https://a.example/guide"])
                                              (do (hours-pass! bench 2)
                                                  (web! bench ["read" "https://A.example/guide?utm_source=x#top"]))]))]
             (match? {:asked 1
                      :same-file true
                      :file-text manual
                      :permissions ["rw-------" "rwx------"]
                      :whole-text [manual manual]
                      :notes [false true]
                      :short true
                      :booked [["read" "ok" 1] ["read" "cached" 0]]}
                     {:asked (times-asked bench "/v2/scrape")
                      :same-file (= (get-in paid [:saved :file]) (get-in saved [:saved :file]))
                      :file-text (slurp (get-in paid [:saved :file]))
                      :permissions (mapv #(fs/posix->str (fs/posix-file-permissions %))
                                         [(get-in paid [:saved :file]) (fs/parent (get-in paid [:saved :file]))])
                      :whole-text (mapv #(get-in % [:page :text]) [paid saved])
                      :notes (mapv #(str/includes? (:text %) "Saved copy, 2 hours old.") [paid saved])
                      :short (< (count (:text saved)) 500)
                      :booked (outcomes bench)})))

(defflow a-fresh-read-pays-again-and-renews-the-copy-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "the new text replaces the old one, and a short page is never kept"
             [bench (flow/get-state identity)
              pages
              (flow/invoke #(do (answer-with! bench "/v2/scrape"
                                              [(page-answer manual) (page-answer (str manual " New."))
                                               (page-answer "Short.")])
                                (mapv (fn [command-line] (get-in (web! bench command-line) [:page :text]))
                                      [["read" "https://a.example/"] ["read" "https://a.example/" "--fresh"]
                                       ["read" "https://a.example/"] ["read" "https://b.example/"]
                                       ["read" "https://b.example/"]])))]
             (match? {:pages [manual (str manual " New.") (str manual " New.") "Short." "Short."] :asked 4}
                     {:pages pages :asked (times-asked bench "/v2/scrape")})))

(defflow an-old-copy-stands-in-when-the-provider-cannot-be-used-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "it says how old it is and why; a fresh read or a page that is gone is refused"
             [bench (flow/get-state identity)
              answers (flow/invoke
                       #(do (answer-with! bench "/v2/scrape" (page-answer manual))
                            (web! bench ["read" "https://a.example/"])
                            (hours-pass! bench 72)
                            (answer-with! bench "/v2/scrape" {:status 402 :body {:success false :error "No credits"}})
                            (let [old (web! bench ["read" "https://a.example/"])
                                  fresh (web! bench ["read" "https://a.example/" "--fresh"])]
                              (answer-with! bench "/v2/scrape"
                                            (assoc-in (page-answer "Gone") [:body :data :metadata :statusCode]
                                                      404))
                              {:old old :fresh fresh :gone (web! bench ["read" "https://a.example/"])})))]
             (match? {:old {:page {:text manual} :saved {:age-seconds 259200 :instead-of :provider-refused}}
                      :fresh {:refusal {:reason :provider-refused}}
                      :gone {:refusal {:reason :page-error :status 404}}}
                     answers)))

(defflow the-copy-of-the-country-that-could-open-a-page-is-used-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "the first country is not tried again while the second one's copy is fresh"
             [bench (flow/get-state identity)
              _
              (flow/invoke #(do (answer-with! bench "/v2/scrape"
                                              [{:status 500 :body {:success false}} (page-answer manual)])
                                (web! bench ["read" "https://a.example/"])
                                (web! bench ["read" "https://a.example/"])))]
             (match? {:asked 2 :booked [["US" "failed"] ["BR" "ok"] ["BR" "cached"]]}
                     {:asked (times-asked bench "/v2/scrape")
                      :booked (mapv (juxt :country :outcome) (booked bench))})))

(defflow saved-copies-need-no-key-and-no-ledger-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "a copy costs nothing, so it is given even when nothing can be counted"
             [bench (flow/get-state identity)
              answer (flow/invoke #(do (web! bench ["search" "tea"])
                                       (web! (-> bench
                                                 (assoc-in [:settings :api-key-command] ["false"])
                                                 (assoc-in [:settings :budget :ledger] "/dev/null/usage.sqlite"))
                                             ["search" "tea"])))]
             (match? {:results [{:title "Tea"}] :saved {:age-seconds 0}} answer)))

(defflow without-a-cache-everything-is-asked-for-and-shown-whole-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "switched off, or in a place that cannot be written"
             [bench (flow/get-state identity)
              answers (flow/invoke #(do (answer-with! bench "/v2/scrape" (page-answer manual))
                                        (mapv (fn [change]
                                                (web! (update-in bench [:settings :cache] merge change)
                                                      ["read" "https://a.example/"]))
                                              [{:enabled false} {:enabled false} {:dir "/dev/null/cache"}])))]
             (match? {:asked 3 :whole [true true true] :saved [nil nil nil]}
                     {:asked (times-asked bench "/v2/scrape")
                      :whole (mapv #(str/includes? (:text %) manual) answers)
                      :saved (mapv :saved answers)})))

(defflow a-result-too-large-to-keep-is-refused-with-its-size-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "it was paid for, and says so in the ledger"
             [bench (flow/get-state #(assoc-in % [:settings :cache :max-entry-bytes] 25000))
              refused (flow/invoke #(do (answer-with! bench "/v2/scrape" (page-answer manual))
                                        (web! bench ["read" "https://a.example/"])))
              just-fits (flow/invoke #(web! (assoc-in bench [:settings :cache :max-entry-bytes] (count manual))
                                            ["read" "https://a.example/"]))]
             (match? {:refused {:refusal {:reason :result-too-large :bytes (count manual) :limit 25000}}
                      :just-fits {:page {:text manual} :saved {:file string?}}
                      :booked [["read" "failed" 1] ["read" "ok" 1]]}
                     {:refused refused :just-fits just-fits :booked (outcomes bench)})))

(defflow a-long-page-answers-what-it-was-opened-for-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "by the end of its address, or else by the search that found it; a short page is simply shown"
             [bench (flow/get-state identity)
              shown (flow/invoke
                     #(let [passages (fn [address]
                                       (second (re-find #"(?s)Passages about \"([^\"]+)\":\n\nLine \d+:\n## Leaves"
                                                        (:text (web! bench ["read" address])))))]
                        (answer-with! bench "/v2/scrape" (page-answer manual))
                        (web! bench ["search" "add them"])
                        (let [answers [(passages "https://a.example/") (passages "https://a.example/#leaves")
                                       (passages "https://b.example/") (passages "https://b.example/#leaves")
                                       (passages "https://b.example/#coffee")]]
                          (answer-with! bench "/v2/scrape" (page-answer "## Leaves\n\nAdd them."))
                          (conj answers (passages "https://c.example/#leaves")))))]
             (match? {:shown ["add them" "leaves" nil "leaves" nil nil] :asked 3}
                     {:shown shown :asked (times-asked bench "/v2/scrape")})))

(defflow a-copy-remembers-where-its-page-came-from-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "the redirect is told by the paid read and by the copy"
             [bench (flow/get-state identity)
              places (flow/invoke #(do (answer-with! bench "/v2/scrape" (assoc-in (page-answer manual)
                                                                                  [:body :data :metadata :url]
                                                                                  "https://b.example/"))
                                       (mapv (fn [_]
                                               (get-in (web! bench ["read" "https://a.example/"])
                                                       [:page :redirected-to]))
                                             [1 2])))]
             (match? ["https://b.example/" "https://b.example/"] places)))

(defflow a-damaged-copy-counts-as-none-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "text that is missing, and a description that cannot be read"
             [bench (flow/get-state identity)
              _ (flow/invoke #(do (answer-with! bench "/v2/scrape" (page-answer manual))
                                  (let [{{:keys [file]} :saved} (web! bench ["read" "https://a.example/"])]
                                    (fs/delete file)
                                    (web! bench ["read" "https://a.example/"])
                                    (spit (str/replace file #"md$" "edn") "{:kind :page}")
                                    (web! bench ["read" "https://a.example/"]))))]
             (match? 3 (times-asked bench "/v2/scrape"))))

(defflow copies-are-listed-and-cleared-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "all of them or those of one site; other files in the folder stay"
             [bench (flow/get-state identity)
              lists (flow/invoke
                     #(let [listed (fn [] (mapv (juxt :kind :about :expired) (:copies (web! bench ["cache" "list"]))))]
                        (answer-with! bench "/v2/scrape" (page-answer manual))
                        (web! bench ["read" "https://a.example/guide"])
                        (hours-pass! bench 1)
                        (web! bench ["read" "https://www.b.example/guide"])
                        (hours-pass! bench 1)
                        (web! bench ["search" "tea"])
                        (hours-pass! bench 1)
                        (spit (str (:folder bench) "/cache/notes.md") "mine")
                        [(listed)
                         (:cleared (web! bench ["cache" "clear" "--site" "b.example" "--site" "c.example"]))
                         (listed)
                         (:cleared (web! bench ["cache" "clear"]))
                         (listed)
                         (slurp (str (:folder bench) "/cache/notes.md"))]))]
             (match? [[[:search "tea" true] [:page "https://www.b.example/guide" false]
                       [:page "https://a.example/guide" false]]
                      1
                      [[:search "tea" true] [:page "https://a.example/guide" false]]
                      2
                      []
                      "mine"]
                     lists)))

(defflow saving-makes-room-by-dropping-the-least-recently-used-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "with room for two pages, the one used last stays"
             [bench (flow/get-state #(assoc-in % [:settings :cache :max-total-bytes] 65000))
              kept (flow/invoke #(do (answer-with! bench "/v2/scrape" (page-answer manual))
                                     (doseq [page ["a" "b" "a" "c"]]
                                       (hours-pass! bench 1)
                                       (web! bench ["read" (str "https://" page ".example/")]))
                                     (set (map :about (:copies (web! bench ["cache" "list"]))))))]
             (match? #{"https://a.example/" "https://c.example/"} kept)))

(defflow a-page-larger-than-all-the-room-is-shown-whole-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "because its file is gone again at once"
             [bench (flow/get-state #(assoc-in % [:settings :cache :max-total-bytes] 1))
              answer (flow/invoke #(do (answer-with! bench "/v2/scrape" (page-answer manual))
                                       (web! bench ["read" "https://a.example/"])))]
             (match? {:whole true :saved nil}
                     {:whole (str/includes? (:text answer) manual) :saved (:saved answer)})))

(defflow a-copy-that-cannot-be-written-leaves-nothing-behind-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "the page is shown whole, and its draft is gone"
             [bench (flow/get-state identity)
              answer (flow/invoke #(do (answer-with! bench "/v2/scrape" (page-answer manual))
                                       (with-redefs [fs/move (fn [& _] (throw (IOException. "disk full")))]
                                         (web! bench ["read" "https://a.example/"]))))]
             (match? {:whole true :left []}
                     {:whole (str/includes? (:text answer) manual)
                      :left (mapv str (fs/glob (get-in bench [:settings :cache :dir]) "draft*"))})))

(defflow two-jobs-asking-for-the-same-page-pay-once-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "the second waits for the first and gets its copy"
             [{:keys [folder] :as bench} (flow/get-state identity)
              exits (flow/invoke
                     #(do (answer-with! bench "/v2/scrape" (assoc (page-answer manual) :delay-ms 700))
                          (fs/copy "bb.edn" (fs/path folder "bb.edn"))
                          (fs/create-sym-link (fs/path folder "src") (fs/absolutize "src"))
                          (->> (repeatedly 3
                                           (fn []
                                             (process/process {:cmd
                                                               ["bb" "--config" (str (fs/path folder "bb.edn")) "web"
                                                                "read" "https://192.0.2.1/"]
                                                               :out :string :err :string})))
                               doall
                               (mapv (fn [job] (:exit (deref job 60000 nil)))))))]
             (match? {:exits [0 0 0] :asked 1}
                     {:exits exits :asked (times-asked bench "/v2/scrape")})))

(defflow a-page-that-became-short-replaces-its-old-copy-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "the copy goes, though the short page itself is not kept"
             [bench (flow/get-state identity)
              copies (flow/invoke #(do (answer-with! bench "/v2/scrape" (page-answer manual))
                                       (web! bench ["read" "https://a.example/"])
                                       (answer-with! bench "/v2/scrape" (page-answer "Short."))
                                       (web! bench ["read" "https://a.example/" "--fresh"])
                                       (:copies (web! bench ["cache" "list"]))))]
             (match? [] copies)))

(defflow a-copy-whose-text-changed-counts-as-none-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "its size no longer fits its description"
             [bench (flow/get-state identity)
              _ (flow/invoke #(do (answer-with! bench "/v2/scrape" (page-answer manual))
                                  (let [{{:keys [file]} :saved} (web! bench ["read" "https://a.example/"])]
                                    (spit file "half of it")
                                    (web! bench ["read" "https://a.example/"]))))]
             (match? 2 (times-asked bench "/v2/scrape"))))

(defflow a-folder-that-others-can-open-is-no-place-for-copies-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "it is refused, and nothing is asked"
             [bench (flow/get-state identity)
              answer (flow/invoke #(let [dir (get-in bench [:settings :cache :dir])]
                                     (fs/create-dirs dir)
                                     (fs/set-posix-file-permissions dir "rwxr-x---")
                                     (web! bench ["read" "https://a.example/"])))]
             (match? {:answer {:refusal {:reason :cache-unavailable}} :asked 0}
                     {:answer answer :asked (times-asked bench "/v2/scrape")})))

(defflow copies-in-a-folder-opened-to-others-since-are-not-used-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "it is refused, and the page is not paid for again"
             [bench (flow/get-state identity)
              answer (flow/invoke #(do (answer-with! bench "/v2/scrape" (page-answer manual))
                                       (web! bench ["read" "https://a.example/"])
                                       (fs/set-posix-file-permissions (get-in bench [:settings :cache :dir])
                                                                      "rwxr-x---")
                                       (web! bench ["read" "https://a.example/"])))]
             (match? {:answer {:refusal {:reason :cache-unavailable}} :asked 1}
                     {:answer answer :asked (times-asked bench "/v2/scrape")})))

(defflow a-copy-of-a-page-that-led-to-a-site-excluded-since-is-not-shown-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "the rules of today count"
             [bench (flow/get-state identity)
              answer (flow/invoke #(do (answer-with! bench "/v2/scrape"
                                                     (assoc-in (page-answer manual) [:body :data :metadata :url]
                                                               "https://b.example/"))
                                       (web! bench ["read" "https://a.example/"])
                                       (web! (update-in bench [:settings :excluded-sites] conj "b.example")
                                             ["read" "https://a.example/"])))]
             (match? {:refusal {:reason :excluded-site :group :configured-site}} answer)))
