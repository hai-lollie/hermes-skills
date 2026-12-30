(ns firecrawl-web.logic.usage
  (:import [java.time Instant ZoneId]))

(defn estimated-tokens
  "About how many tokens a text takes: one for every four characters."
  [text]
  (quot (+ (count text) 3) 4))

(defn- summed
  "The sum of one figure over calls, a missing one counting as nothing."
  [figure calls]
  (transduce (keep figure) + 0 calls))

(defn- tokens-saved
  "The tokens a plain read would have shown more; nil when the full size is unknown."
  [most-tokens-shown {:keys [tokens_returned tokens_full]}]
  (when (and tokens_returned tokens_full)
    (max 0 (- (min tokens_full (or most-tokens-shown tokens_full)) tokens_returned))))

(defn- figures
  "What a report says about some calls."
  [most-tokens-shown calls]
  {:calls (count calls)
   :cached (count (filter (comp #{"cached" "stale"} :outcome) calls))
   :credits (summed :credits calls)
   :tokens-returned (summed :tokens_returned calls)
   :tokens-saved (summed (partial tokens-saved most-tokens-shown) calls)})

(defn- day-of
  "The day of a call where the user lives."
  [time-zone {:keys [at]}]
  (str (.toLocalDate (.atZone (Instant/parse at) (ZoneId/of time-zone)))))

(defn report
  "The totals of some calls, and the same for each day, command, site or country."
  [{:keys [time-zone by most-tokens-shown]} calls]
  (let [group-of (case by
                   :day (partial day-of time-zone)
                   :command :command
                   :site #(or (:host %) "no site")
                   :country :country)
        groups (for [[group its-calls] (group-by group-of calls)]
                 (assoc (figures most-tokens-shown its-calls) :group group))]
    {:total (figures most-tokens-shown calls)
     :groups (vec (if (= :day by)
                    (sort-by :group groups)
                    (sort-by (juxt (comp - :credits) :group) groups)))}))
