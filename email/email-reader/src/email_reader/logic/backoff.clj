(ns email-reader.logic.backoff)

(defn retry-delays
  "Milliseconds before each retry, doubling from the base up to the cap."
  [{:keys [attempts base-delay-ms max-delay-ms] :or {attempts 1}}]
  (->> (iterate #(* 2 %) base-delay-ms)
       (map #(min % max-delay-ms))
       (take (dec attempts))
       vec))
