(ns email-reader.logic.backoff)

(defn retry-delays
  "Milliseconds before each retry, doubling from the base up to the cap."
  [{:keys [attempts base-delay-ms max-delay-ms] :or {attempts 1}}]
  (if (< attempts 2)
    []
    (->> (iterate #(min (* 2 %) max-delay-ms) (min base-delay-ms max-delay-ms))
         (take (dec attempts))
         vec)))
