(ns firecrawl-web.ledger-flow-test
  (:require [babashka.fs :as fs]
            [firecrawl-web.plugin.ledger :as ledger]
            [state-flow.api :as flow :refer [defflow match?]])
  (:import [java.time Instant]))

(def ^:private noon (Instant/parse "2026-03-15T12:00:00Z"))
(def ^:private next-month (Instant/parse "2026-04-01T00:00:00Z"))

(defn- fresh-budget!
  "A budget of ten credits a month whose ledger does not exist yet."
  []
  (let [folder (fs/create-temp-dir {:prefix "firecrawl-web-ledger"})]
    {:folder folder
     :budget {:max-credits-per-month 10 :timezone "UTC" :ledger (str (fs/path folder "private" "usage.sqlite"))}}))

(defn- remove-ledger!
  "Delete the folder of a test's ledger."
  [{:keys [folder]}]
  (fs/delete-tree folder))

(defn- a-search
  "A search call that may cost some credits."
  [credits]
  {:via "terminal" :command "search" :host nil :country "US" :most-credits credits})

(defn- refusal-of!
  "What a refused action says; :accepted when it was not refused."
  [action!]
  (try
    (action!)
    :accepted
    (catch clojure.lang.ExceptionInfo refusal
      (ex-data refusal))))

(defflow a-call-is-counted-at-its-highest-cost-until-the-real-one-is-known-flow
  {:init fresh-budget! :cleanup remove-ledger!}
  (flow/flow "a reservation counts in full, then only what the call really cost"
             [budget (flow/get-state :budget)
              before (flow/invoke #(ledger/month-total! budget noon))
              call-id (flow/invoke #(ledger/reserve! budget (a-search 6) noon))
              reserved (flow/invoke #(ledger/month-total! budget noon))
              _ (flow/invoke #(ledger/settle! budget call-id {:outcome :ok :credits 2 :tokens-returned 90
                                                              :tokens-full nil :duration-ms 400}))
              settled (flow/invoke #(ledger/month-total! budget noon))]
             (match? [0 6 2] [before reserved settled])))

(defflow a-call-that-never-reported-its-cost-stays-counted-flow
  {:init fresh-budget! :cleanup remove-ledger!}
  (flow/flow "a failed call without a known cost keeps its reservation"
             [budget (flow/get-state :budget)
              total (flow/invoke #(let [call-id (ledger/reserve! budget (a-search 6) noon)]
                                    (ledger/settle! budget call-id {:outcome :failed :credits nil :duration-ms 9})
                                    (ledger/month-total! budget noon)))]
             (match? 6 total)))

(defflow the-monthly-limit-refuses-the-call-that-would-pass-it-flow
  {:init fresh-budget! :cleanup remove-ledger!}
  (flow/flow "ten credits allow six and then four, and nothing more until the next month"
             [budget (flow/get-state :budget)
              answers (flow/invoke #(mapv (fn [[credits at]]
                                            (refusal-of! (fn [] (ledger/reserve! budget (a-search credits) at))))
                                          [[6 noon] [5 noon] [4 noon] [1 noon] [10 next-month]]))]
             (match? [:accepted
                      {:reason :monthly-limit :limit 10 :used 6 :needed 5}
                      :accepted
                      {:reason :monthly-limit :limit 10 :used 10 :needed 1}
                      :accepted]
                     answers)))

(defflow without-a-monthly-limit-every-call-is-allowed-and-still-counted-flow
  {:init fresh-budget! :cleanup remove-ledger!}
  (flow/flow "a budget without the key counts and never refuses"
             [budget (flow/get-state :budget)
              total (flow/invoke #(let [unlimited (dissoc budget :max-credits-per-month)]
                                    (dotimes [_ 3] (ledger/reserve! unlimited (a-search 500) noon))
                                    (ledger/month-total! unlimited noon)))]
             (match? 1500 total)))

(defflow calls-made-at-once-cannot-pass-the-limit-together-flow
  {:init fresh-budget! :cleanup remove-ledger!}
  (flow/flow "of twenty calls racing for five credits, five are allowed"
             [budget (flow/get-state :budget)
              outcome (flow/invoke
                       #(let [five (assoc budget :max-credits-per-month 5)
                              racing (doall (repeatedly 20 (fn [] (future (refusal-of!
                                                                           (fn []
                                                                             (ledger/reserve! five (a-search 1)
                                                                                                noon)))))))
                              answers (mapv (fn [call] (deref call 60000 :too-late)) racing)]
                          {:answers (frequencies (map (fn [answer] (or (:reason answer) answer)) answers))
                           :total (ledger/month-total! five noon)}))]
             (match? {:answers {:accepted 5 :monthly-limit 15} :total 5} outcome)))

(defflow a-ledger-that-cannot-be-written-refuses-the-call-flow
  {:init fresh-budget! :cleanup remove-ledger!}
  (flow/flow "a file where the folder should be"
             [{:keys [budget folder]} (flow/get-state identity)
              answer (flow/invoke #(do (spit (str (fs/path folder "private")) "")
                                       (refusal-of! (fn [] (ledger/reserve! budget (a-search 1) noon)))))]
             (match? {:reason :ledger-unavailable} answer)))

(defflow the-ledger-belongs-to-its-owner-and-keeps-text-as-text-flow
  {:init fresh-budget! :cleanup remove-ledger!}
  (flow/flow "only the owner can read it, and text shaped like a command is only stored"
             [budget (flow/get-state :budget)
              outcome (flow/invoke
                       #(do (ledger/reserve! budget (assoc (a-search 1) :host "x'); drop table calls; --") noon)
                            {:permissions (mapv (fn [file] (fs/posix->str (fs/posix-file-permissions file)))
                                                [(:ledger budget) (fs/parent (:ledger budget))])
                             :total (ledger/month-total! budget noon)}))]
             (match? {:permissions ["rw-------" "rwx------"] :total 1} outcome)))

(defflow the-calls-of-one-month-are-listed-with-their-counted-credits-flow
  {:init fresh-budget! :cleanup remove-ledger!}
  (flow/flow "calls of another month stay out, and an open reservation shows its highest cost"
             [budget (flow/get-state :budget)
              calls (flow/invoke
                     #(let [call-id (ledger/reserve! budget (assoc (a-search 4) :host "a.example") noon)]
                        (ledger/settle! budget call-id {:outcome :ok :credits 1 :tokens-returned 90 :tokens-full 700
                                                        :duration-ms 5})
                        (ledger/reserve! budget (a-search 3) noon)
                        (ledger/reserve! budget (a-search 2) next-month)
                        (ledger/calls-of-month! budget noon)))]
             (match? [{:at "2026-03-15T12:00:00Z" :command "search" :host "a.example" :country "US" :outcome "ok"
                       :credits 1 :tokens_returned 90 :tokens_full 700}
                      {:host nil :outcome "reserved" :credits 3 :tokens_returned nil}]
                     calls)))
