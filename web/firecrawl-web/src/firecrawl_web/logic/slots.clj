(ns firecrawl-web.logic.slots)

(def request
  "What to ask the provider for the pages an account may read at once."
  {:method :get :path "/team/queue-status"})

(def poll-ms
  "How long to wait before looking for a free place again."
  200)

(def ^:private smallest-plan
  "The pages at once that every plan allows."
  2)

(defn parallel
  "The pages an account may read at once, and those being read now."
  [{:keys [maxConcurrency activeJobsInQueue]}]
  {:most (when (pos-int? maxConcurrency) maxConcurrency)
   :active activeJobsInQueue})

(defn usable
  "How many pages this skill may read at once, given what the account allows, if known."
  [{most :max :keys [leave-free]} allowed]
  (let [shared (max 1 (- (or allowed smallest-plan) leave-free))]
    (if (= :auto most)
      shared
      (min most shared))))

(defn for-pages
  "How many places a job of several pages takes, leaving one for others when it can."
  [usable pages]
  (min pages (max 1 (dec usable))))
