(ns firecrawl-web.slots-flow-test
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [firecrawl-web.fake-provider :as fake]
            [firecrawl-web.workbench :refer [answer-with! asked-bodies booked clear-workbench! hours-pass! page-answer
                                             web! workbench!]]
            [state-flow.api :as flow :refer [defflow match?]])
  (:import [java.nio.channels FileChannel]
           [java.nio.file OpenOption StandardOpenOption]))

(defn- times-looked-up
  "How often the provider was asked for the account's limit."
  [bench]
  (count (asked-bodies bench fake/queue-path)))

(defn- read-page!
  "Read a page nobody read before."
  [bench page]
  (web! bench ["read" (str "https://" page ".example/")]))

(defn- held-place!
  "Occupy one place as another job would; the answer closes it."
  [{:keys [folder]} place]
  (fs/create-dirs (fs/path folder "slots"))
  (let [channel (FileChannel/open (fs/path folder "slots" (str place ".lock"))
                                  (into-array OpenOption [StandardOpenOption/CREATE StandardOpenOption/WRITE]))]
    (.lock channel)
    channel))

(defflow jobs-at-once-stay-within-the-account-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "of eight jobs, three read at a time, because the account allows four and one is left free"
             [{:keys [folder provider] :as bench} (flow/get-state identity)
              exits (flow/invoke
                     #(do (answer-with! bench "/v2/scrape" (assoc (page-answer "Boil water.") :delay-ms 600))
                          (fs/copy "bb.edn" (fs/path folder "bb.edn"))
                          (fs/create-sym-link (fs/path folder "src") (fs/absolutize "src"))
                          (->> (range 1 9)
                               (mapv (fn [number]
                                       (process/process {:cmd ["bb" "--config" (str (fs/path folder "bb.edn")) "web"
                                                               "read" (str "https://192.0.2." number "/")]
                                                         :out :string :err :string})))
                               (mapv (fn [job] (:exit (deref job 60000 nil)))))))]
             (match? {:exits [0 0 0 0 0 0 0 0] :busy {:now 0 :peak 3}}
                     {:exits exits :busy @(:busy provider)})))

(defflow the-limit-is-asked-for-once-a-day-and-not-for-searches-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "a search needs no place"
             [bench (flow/get-state identity)
              counts (flow/invoke #(mapv (fn [action!] (action!) (times-looked-up bench))
                                         [(fn [] (web! bench ["search" "tea"]))
                                          (fn [] (read-page! bench "a"))
                                          (fn [] (hours-pass! bench 23) (read-page! bench "b"))
                                          (fn [] (hours-pass! bench 1) (read-page! bench "c"))]))]
             (match? [0 1 1 2] counts)))

(defflow a-job-without-a-place-gives-up-before-paying-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "it waits as long as configured, and goes on once a place is free"
             [bench (flow/get-state identity)
              answers (flow/invoke
                       #(let [others (mapv (partial held-place! bench) [0 1 2])
                              refused (read-page! bench "a")
                              asked (count (asked-bodies bench "/v2/scrape"))]
                          (.close ^FileChannel (peek others))
                          (let [allowed (read-page! bench "a")
                                again (read-page! bench "b")]
                            (run! (fn [other] (.close ^FileChannel other)) (pop others))
                            {:refused refused :asked asked :allowed allowed :again again})))]
             (match? {:answers {:refused {:refusal {:reason :no-free-slot :slots 3}} :asked 0
                                :allowed {:page {:title "Guide"}} :again {:page {:title "Guide"}}}
                      :booked ["ok" "ok"]}
                     {:answers answers :booked (mapv :outcome (booked bench))})))

(defflow an-unknown-limit-counts-as-the-smallest-plan-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "one place for this skill, and the question is asked again next time"
             [bench (flow/get-state identity)
              answers (flow/invoke
                       #(do (answer-with! bench fake/queue-path {:status 500 :body {:success false}})
                            (with-open [_ ^FileChannel (held-place! bench 0)]
                              [(read-page! bench "a") (read-page! bench "a")])))]
             (match? {:answers [{:refusal {:reason :no-free-slot :slots 1}} {:refusal {:reason :no-free-slot}}]
                      :looked-up 2}
                     {:answers answers :looked-up (times-looked-up bench)})))

(defflow a-job-looks-again-until-its-time-is-over-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "every fifth of a second, and not at all when it may not wait"
             [bench (flow/get-state identity)
              waits (flow/invoke
                     #(do (answer-with! bench fake/queue-path (fake/queue-answer 2))
                          (with-open [_ ^FileChannel (held-place! bench 0)]
                            (mapv (fn [most-ms]
                                    (reset! (:waits bench) [])
                                    (read-page! (assoc-in bench [:settings :concurrency :max-wait-ms] most-ms) "a")
                                    @(:waits bench))
                                  [0 1 400 401]))))]
             (match? [[] [200] [200 200] [200 200 200]] waits)))

(defflow asking-for-the-credits-renews-the-limit-flow
  {:init workbench! :cleanup clear-workbench!}
  (flow/flow "a read after it does not ask again; an answer without a limit is said to be unknown"
             [bench (flow/get-state identity)
              told (flow/invoke #(do (web! bench ["credits"])
                                     (read-page! bench "a")
                                     (let [looked-up (times-looked-up bench)]
                                       (answer-with! bench fake/queue-path {:status 200 :body {:success true}})
                                       {:looked-up looked-up :parallel (:parallel (web! bench ["credits"]))})))]
             (match? {:looked-up 1 :parallel {:account nil :skill 1}} told)))
