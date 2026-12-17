(ns email-reader.logic.pagination)

(defn- page-stop
  "The gap that ends the walk after this page, or nil when the next page should be read."
  [{:keys [max-pages page-support?]} {:keys [pages seen-tokens]} next-page capped?]
  (cond
    capped? :envelope-cap-reached
    (nil? next-page) nil
    (not page-support?) :pagination-unsupported
    (contains? seen-tokens next-page) :page-token-repeated
    (>= pages max-pages) :page-cap-reached))

(defn- resume-point
  "Where a later walk continues after a cap, or nil when the walk cannot resume."
  [stop page-token next-page page-fit?]
  (when (#{:envelope-cap-reached :page-cap-reached} stop)
    {:page-token (if page-fit? next-page page-token)
     :page-complete? page-fit?}))

(defn- coverage
  "The walk's final account: envelopes read, visible gaps, and how to resume."
  [{:keys [envelopes gaps]} resume history-exhausted?]
  {:envelopes envelopes
   :gaps gaps
   :resume resume
   :history-exhausted? history-exhausted?})

(defn walk
  "Read pages from `page-at` (page token to page) within the limits, reporting every coverage gap."
  [{:keys [max-envelopes page] :as limits} page-at]
  (loop [progress {:page-token page :pages 0 :seen-tokens #{page} :envelopes [] :gaps []}]
    (let [{:keys [page-token envelopes]} progress
          {page-envelopes :envelopes next-page :next-page error :error page-gaps :gaps} (page-at page-token)
          read-progress (-> progress
                            (update :pages inc)
                            (update :gaps into page-gaps))]
      (if error
        (coverage (update read-progress :gaps conj {:gap :search-failed :error error}) nil false)
        (let [remaining (- max-envelopes (count envelopes))
              page-fit? (<= (count page-envelopes) remaining)
              capped? (or (not page-fit?) (and (some? next-page) (= (count page-envelopes) remaining)))
              kept (update read-progress :envelopes into (take remaining page-envelopes))
              stop (page-stop limits read-progress next-page capped?)]
          (cond
            stop (coverage (update kept :gaps conj {:gap stop})
                           (resume-point stop page-token next-page page-fit?)
                           false)
            (nil? next-page) (coverage kept nil true)
            :else (recur (-> kept
                             (assoc :page-token next-page)
                             (update :seen-tokens conj next-page)))))))))
