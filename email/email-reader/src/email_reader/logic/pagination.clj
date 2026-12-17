(ns email-reader.logic.pagination)

(defn- page-stop
  "The gap that ends the walk after this page, or nil when the next page should be read."
  [{:keys [max-pages page-support?]} {:keys [pages seen-tokens]} next-page capped? page-fit?]
  (cond
    (and capped? (not page-fit?)) :envelope-cap-reached
    (nil? next-page) nil
    (not page-support?) :pagination-unsupported
    (contains? seen-tokens next-page) :page-token-repeated
    capped? :envelope-cap-reached
    (>= pages max-pages) :page-cap-reached))

(defn- resume-point
  "Where a later walk continues after a cap, or nil when it cannot resume."
  [stop page-token next-page page-fit? kept-envelopes]
  (when (#{:envelope-cap-reached :page-cap-reached} stop)
    (if page-fit?
      {:page-token next-page :page-complete? true}
      {:page-token page-token :page-complete? false :after-envelope-id (:id (peek kept-envelopes))})))

(defn- after-anchor
  "The envelopes after the anchor, or all of them with a gap when the anchor is gone."
  [page-envelopes anchor-id]
  (if (some #(= anchor-id (:id %)) page-envelopes)
    {:envelopes (vec (rest (drop-while #(not= anchor-id (:id %)) page-envelopes))) :gaps []}
    {:envelopes page-envelopes :gaps [{:gap :resume-anchor-missing :envelope-id anchor-id}]}))

(defn- coverage
  "The walk's final account: envelopes read, visible gaps, and how to resume."
  [{:keys [envelopes gaps]} resume history-exhausted?]
  {:envelopes envelopes
   :gaps gaps
   :resume resume
   :history-exhausted? history-exhausted?})

(defn- without-page-budget
  "A walk allowed no pages: nothing read, resuming where it was asked to start."
  [page-token after-envelope-id]
  (coverage {:envelopes [] :gaps [{:gap :page-cap-reached}]}
            (cond-> {:page-token page-token :page-complete? (nil? after-envelope-id)}
              after-envelope-id (assoc :after-envelope-id after-envelope-id))
            false))

(defn walk
  "Read pages from page-at within the limits, reporting every coverage gap."
  [{:keys [max-envelopes max-pages page-token after-envelope-id] :as limits} page-at]
  (if (< max-pages 1)
    (without-page-budget page-token after-envelope-id)
    (loop [progress {:page-token page-token :pages 0 :seen-tokens #{page-token} :envelopes [] :gaps []}]
      (let [{:keys [envelopes pages] current-token :page-token} progress
            {listed :envelopes next-page :next-page error :error page-gaps :gaps} (page-at current-token)
            {page-envelopes :envelopes anchor-gaps :gaps} (if (and after-envelope-id (zero? pages))
                                                            (after-anchor listed after-envelope-id)
                                                            {:envelopes listed :gaps []})
            read-progress (-> progress
                              (update :pages inc)
                              (update :gaps into (concat page-gaps anchor-gaps)))]
        (if error
          (coverage (update read-progress :gaps conj {:gap :search-failed :error error}) nil false)
          (let [remaining (- max-envelopes (count envelopes))
                page-fit? (<= (count page-envelopes) remaining)
                capped? (or (not page-fit?) (and (some? next-page) (= (count page-envelopes) remaining)))
                kept (update read-progress :envelopes into (take remaining page-envelopes))
                stop (page-stop limits read-progress next-page capped? page-fit?)]
            (cond
              stop (coverage (update kept :gaps conj {:gap stop})
                             (resume-point stop current-token next-page page-fit? (:envelopes kept))
                             false)
              (nil? next-page) (coverage kept nil true)
              :else (recur (-> kept
                               (assoc :page-token next-page)
                               (update :seen-tokens conj next-page))))))))))
