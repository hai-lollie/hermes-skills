(ns email-reader.plugin.retry
  (:require [email-reader.logic.backoff :as backoff]))

(defn- command-failure?
  "True for a failed mail command that asking again can fix: not a refused page token."
  [failure]
  (let [data (ex-data failure)]
    (and (contains? data :exit)
         (not (:page-token-rejected? data)))))

(defn marking-page-token-refusal!
  "Answer (call), marking a failure whose data refused? recognizes as a refused page token."
  [refused? call]
  (try
    (call)
    (catch clojure.lang.ExceptionInfo failure
      (throw (if (refused? (ex-data failure))
               (ex-info (ex-message failure) (assoc (ex-data failure) :page-token-rejected? true) failure)
               failure)))))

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
