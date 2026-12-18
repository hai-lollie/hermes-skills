(ns email-reader.process-flow-test
  (:require [clojure.string :as str]
            [email-reader.plugin.process :as process]
            [email-reader.workspace :as workspace]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.lang ProcessHandle]))

(defn- refusal
  "Run a command expected to fail and answer the failure's message and data."
  [argv options]
  (try
    (process/command-output! argv options)
    ::finished
    (catch clojure.lang.ExceptionInfo failure
      {:message (ex-message failure) :data (ex-data failure)})))

(defn- alive?
  "True while the process with this id runs, counting an unreaped zombie as alive."
  [pid]
  (let [handle (ProcessHandle/of pid)]
    (and (.isPresent handle) (.isAlive (.get handle)))))

(defn- outlives-the-wait?
  "True when the process recorded in the PID file is still present after two seconds."
  [pid-file]
  (let [pid (parse-long (str/trim (slurp pid-file)))
        deadline (+ (System/nanoTime) (* 2000 1000000))]
    (loop []
      (cond
        (not (alive? pid)) false
        (< (System/nanoTime) deadline) (do (Thread/sleep 20) (recur))
        :else true))))

(defflow finished-command-answers-standard-output-flow
  (flow/flow "a command that exits cleanly answers its standard output"
             [output (flow/invoke #(process/command-output! ["sh" "-c" "printf 'synthetic output'"]
                                                            {:timeout-ms 10000}))]
             (match? "synthetic output" output)))

(defflow failed-command-reports-exit-and-stderr-flow
  (flow/flow "a failing command is refused with its exit status and standard error"
             [failure (flow/invoke #(refusal ["sh" "-c" "echo 'synthetic failure' >&2; exit 2"]
                                             {:timeout-ms 10000}))]
             (match? {:message "Mail command failed"
                      :data {:exit 2 :stderr "synthetic failure\n"}}
                     failure)))

(defflow accepted-exit-status-answers-output-flow
  (flow/flow "an exit status the caller accepts still answers standard output"
             [output (flow/invoke #(process/command-output! ["sh" "-c" "printf 'partial page'; exit 3"]
                                                            {:timeout-ms 10000 :accepted-exits #{0 3}}))]
             (match? "partial page" output)))

(defflow timed-out-command-stops-its-children-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a command past its deadline is refused and its whole process group stops"
             [workspace (flow/get-state :workspace)
              :let [pid-file (str workspace "/child.pid")]
              failure (flow/invoke #(refusal ["sh" "-c" (str "sleep 30 & echo $! > " pid-file "; wait")]
                                             {:timeout-ms 500}))
              child-alive? (flow/invoke #(outlives-the-wait? pid-file))]
             (match? {:message "Mail command timed out" :data {:timeout-ms 500}} failure)
             (match? false child-alive?)))

(defflow timed-out-output-stops-a-term-ignoring-descendant-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a descendant that ignores TERM and holds the output pipe is killed after the grace period"
             [workspace (flow/get-state :workspace)
              :let [pid-file (str workspace "/stubborn.pid")]
              failure (flow/invoke #(refusal ["sh" "-c" (str "sh -c 'trap \"\" TERM; echo $$ > " pid-file
                                                             "; while :; do sleep 1; done' &")]
                                             {:timeout-ms 1000}))
              stubborn-alive? (flow/invoke #(outlives-the-wait? pid-file))]
             (match? {:message "Mail command timed out"} failure)
             (match? false stubborn-alive?)))

(defflow exited-command-with-a-lingering-descendant-times-out-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a command that exits while its process group lives on is refused and the group stops"
             [workspace (flow/get-state :workspace)
              :let [pid-file (str workspace "/lingering.pid")]
              failure (flow/invoke #(refusal ["sh" "-c" (str "sleep 30 > /dev/null 2>&1 & echo $! > " pid-file)]
                                             {:timeout-ms 500}))
              lingering-alive? (flow/invoke #(outlives-the-wait? pid-file))]
             (match? {:message "Mail command timed out" :data {:timeout-ms 500}} failure)
             (match? false lingering-alive?)))

(defflow failed-group-signal-still-stops-the-command-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a process group that cannot be signalled is still stopped through its process tree"
             [workspace (flow/get-state :workspace)
              :let [pid-file (str workspace "/child.pid")]
              failure (flow/invoke #(with-redefs-fn {#'process/signal-group!
                                                     (fn [& _] (throw (java.io.IOException. "kill unavailable")))}
                                      (fn [] (refusal ["sh" "-c" (str "sleep 30 & echo $! > " pid-file "; wait")]
                                                      {:timeout-ms 500}))))
              child-alive? (flow/invoke #(outlives-the-wait? pid-file))]
             (match? {:message "Mail command timed out"} failure)
             (match? false child-alive?)))

(defflow group-emptied-after-the-deadline-still-times-out-flow
  (flow/flow "a group that only empties after the deadline is a timeout, not a finished command"
             [failure (flow/invoke #(with-redefs-fn {#'process/group-probe! (fn [_ _] (Thread/sleep 400) :absent)}
                                      (fn [] (refusal ["sh" "-c" "printf 'synthetic output'"] {:timeout-ms 300}))))]
             (match? {:message "Mail command timed out" :data {:timeout-ms 300}} failure)))

(defflow unanswered-group-probe-is-not-an-empty-group-flow
  (flow/flow "a group probe that never answers ends in a timeout, not in a finished command"
             [failure (flow/invoke #(with-redefs-fn {#'process/group-probe! (fn [_ _] :unanswered)}
                                      (fn [] (refusal ["sh" "-c" "printf 'synthetic output'"] {:timeout-ms 500}))))]
             (match? {:message "Mail command timed out" :data {:timeout-ms 500}} failure)))

(defflow failing-group-probe-still-stops-the-group-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a group probe that throws stops the lingering group before the failure propagates"
             [workspace (flow/get-state :workspace)
              :let [pid-file (str workspace "/lingering.pid")
                    real-probe @#'process/group-probe!
                    probes (atom 0)]
              failure (flow/invoke #(with-redefs-fn {#'process/group-probe!
                                                     (fn [group-id wait-ms]
                                                       (if (= 1 (swap! probes inc))
                                                         (throw (java.io.IOException. "probe unavailable"))
                                                         (real-probe group-id wait-ms)))}
                                      (fn []
                                        (try
                                          (process/command-output! ["sh" "-c" (str "sleep 30 > /dev/null 2>&1 & echo $! > " pid-file)]
                                                                   {:timeout-ms 10000})
                                          ::finished
                                          (catch java.io.IOException failure (ex-message failure))))))
              lingering-alive? (flow/invoke #(outlives-the-wait? pid-file))]
             (match? "probe unavailable" failure)
             (match? false lingering-alive?)))
