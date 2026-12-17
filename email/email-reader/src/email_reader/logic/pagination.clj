(ns email-reader.logic.pagination
  (:require [email-reader.logic.message :as message]))

(defn- envelope-identity
  "The identity a resume anchor uses: the provider id, else the RFC Message-ID."
  [envelope]
  (message/first-present (:id envelope) (:messageId envelope) (:message-id envelope)))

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

(defn- anchor-for
  "The resume anchor naming the last kept envelope, or the gap explaining why none can."
  [kept-envelopes page-envelopes]
  (let [anchor (envelope-identity (peek kept-envelopes))]
    (cond
      (nil? anchor) {:gap :resume-anchor-unavailable}
      (< 1 (count (filter #(= anchor (envelope-identity %)) page-envelopes))) {:gap :resume-anchor-ambiguous}
      :else {:anchor anchor})))

(defn- resume-point
  "Where a later walk continues after a cap and any gap preventing it."
  [stop page-token next-page page-fit? kept-envelopes page-envelopes]
  (cond
    (not (#{:envelope-cap-reached :page-cap-reached} stop)) {}
    page-fit? {:resume {:page-token next-page :page-complete? true :after-envelope-id nil}}
    :else (let [{:keys [anchor gap]} (anchor-for kept-envelopes page-envelopes)]
            (if anchor
              {:resume {:page-token page-token :page-complete? false :after-envelope-id anchor}}
              {:gap gap}))))

(defn- after-anchor
  "The envelopes after the anchor, or all of them with a gap when the anchor is gone."
  [page-envelopes anchor-id]
  (if (some #(= anchor-id (envelope-identity %)) page-envelopes)
    {:envelopes (vec (rest (drop-while #(not= anchor-id (envelope-identity %)) page-envelopes))) :gaps []}
    {:envelopes page-envelopes :gaps [{:gap :resume-anchor-missing :envelope-id anchor-id}]}))

(defn- coverage
  "The walk's final account: envelopes read, visible gaps, and how to resume."
  [{:keys [envelopes gaps]} resume history-exhausted?]
  {:envelopes envelopes
   :gaps gaps
   :resume resume
   :history-exhausted? history-exhausted?})

(defn- without-budget
  "A walk allowed nothing: no lookup, the budget's gap, and the resume point it was given."
  [gap page-token after-envelope-id]
  (coverage {:envelopes [] :gaps [{:gap gap}]}
            (cond-> {:page-token page-token :page-complete? (nil? after-envelope-id)}
              after-envelope-id (assoc :after-envelope-id after-envelope-id))
            false))

(defn- stopped
  "The account of a walk stopped by a gap, noting when a capped page cannot be resumed."
  [kept stop current-token next-page page-fit? page-envelopes]
  (let [{:keys [resume gap]} (resume-point stop current-token next-page page-fit?
                                           (:envelopes kept) page-envelopes)]
    (coverage (update kept :gaps into (cond-> [{:gap stop}] gap (conj {:gap gap})))
              resume
              false)))

(defn walk
  "Read pages from page-at within the limits, reporting every coverage gap."
  [{:keys [max-envelopes max-pages page-token after-envelope-id] :as limits} page-at]
  (cond
    (< max-pages 1) (without-budget :page-cap-reached page-token after-envelope-id)
    (< max-envelopes 1) (without-budget :envelope-cap-reached page-token after-envelope-id)
    :else
    (loop [progress {:page-token page-token :pages 0 :seen-tokens #{page-token} :envelopes [] :gaps []}]
      (let [{:keys [envelopes pages] current-token :page-token} progress
            {listed :envelopes next-page :next-page error :error page-gaps :gaps} (page-at current-token)
            listed-progress (-> progress
                                (update :pages inc)
                                (update :gaps into page-gaps))]
        (if error
          (coverage (update listed-progress :gaps conj {:gap :search-failed :error error}) nil false)
          (let [{page-envelopes :envelopes anchor-gaps :gaps} (if (and after-envelope-id (zero? pages))
                                                                (after-anchor listed after-envelope-id)
                                                                {:envelopes listed :gaps []})
                read-progress (update listed-progress :gaps into anchor-gaps)
                remaining (- max-envelopes (count envelopes))
                page-fit? (<= (count page-envelopes) remaining)
                capped? (or (not page-fit?) (and (some? next-page) (= (count page-envelopes) remaining)))
                kept (update read-progress :envelopes into (take remaining page-envelopes))
                stop (page-stop limits read-progress next-page capped? page-fit?)]
            (cond
              stop (stopped kept stop current-token next-page page-fit? page-envelopes)
              (nil? next-page) (coverage kept nil true)
              :else (recur (-> kept
                               (assoc :page-token next-page)
                               (update :seen-tokens conj next-page))))))))))
