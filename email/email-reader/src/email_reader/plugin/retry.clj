(ns email-reader.plugin.retry
  (:require [email-reader.logic.backoff :as backoff]))

(defn- command-failure?
  "True for a mail command that exited unsuccessfully, which asking again can fix."
  [failure]
  (contains? (ex-data failure) :exit))

(defn with-retry!
  "Answer (call), retrying a failed mail command after each backoff delay of the policy."
  [policy call]
  (loop [delays (backoff/retry-delays policy)]
    (let [outcome (try
                    {:value (call)}
                    (catch clojure.lang.ExceptionInfo failure
                      (if (and (seq delays) (command-failure? failure))
                        {:retry failure}
                        (throw failure))))]
      (if (contains? outcome :value)
        (:value outcome)
        (do (Thread/sleep (long (first delays)))
            (recur (rest delays)))))))
