(ns unanswered-email-follow-up.logic.backfill
  (:require [clojure.string :as str]
            [unanswered-email-follow-up.logic.mail :as mail]))

(defn initial-cursor
  "Start a provider mailbox at the oldest history with no stable anchor."
  []
  {:phase :backfill
   :complete? false
   :processed-count 0
   :last-message-id nil
   :last-sent-at nil
   :updated-at nil})

(defn adopt-legacy-fingerprint
  "Rewrite a cursor state stored under the legacy fingerprint to the current one."
  [cursor-state fingerprint legacy-fingerprint]
  (cond-> cursor-state
    (and cursor-state (= legacy-fingerprint (:fingerprint cursor-state)))
    (assoc :fingerprint fingerprint)))

(defn envelopes-after-anchor
  "Select envelopes after an RFC anchor and report whether it was found."
  [envelopes anchor-message-id]
  (if (nil? anchor-message-id)
    {:anchor-found? true :envelopes (vec envelopes)}
    (let [remaining (drop-while #(not= anchor-message-id
                                       (mail/rfc-message-id %))
                                envelopes)]
      {:anchor-found? (boolean (seq remaining))
       :envelopes (if (seq remaining) (vec (rest remaining)) [])})))

(defn envelopes-before-anchor
  "Select newest-first envelopes before an RFC anchor and report whether it was found."
  [envelopes anchor-message-id]
  (if (nil? anchor-message-id)
    {:anchor-found? true :envelopes (vec envelopes)}
    (let [newer (vec (take-while #(not= anchor-message-id
                                        (mail/rfc-message-id %))
                                 envelopes))]
      {:anchor-found? (< (count newer) (count envelopes))
       :envelopes newer})))

(defn- rfc-anchor
  "Find the newest processed message that can anchor a later resume."
  [messages]
  (last (filter #(and (string? (:message-id %))
                      (not (str/blank? (:message-id %)))
                      (:sent-at %))
                messages)))

(defn advance-cursor
  "Advance only complete chunks and retain validated RFC and page resume evidence."
  [cursor messages {:keys [history-exhausted? errors updated-at next-page page-complete?]}]
  (if (seq errors)
    cursor
    (let [anchor (rfc-anchor messages)
          resume-page (some-> next-page str str/trim not-empty)]
      (cond-> (assoc cursor
                     :processed-count (+ (:processed-count cursor) (count messages))
                     :updated-at updated-at)
        anchor (assoc :last-message-id (:message-id anchor)
                      :last-sent-at (:sent-at anchor))
        (and resume-page (not history-exhausted?)) (assoc :next-page resume-page
                                                          :page-complete? (true? page-complete?))
        (or history-exhausted? (nil? resume-page)) (dissoc :next-page :page-complete?)
        history-exhausted? (assoc :phase :incremental :complete? true)))))

(defn restart-incremental-pass
  "Forget a lost page continuation so the next pass starts at page one."
  [cursor]
  (dissoc cursor :incremental-continuation-message-id :incremental-continuation-sent-at
          :next-page :page-complete?))

(defn advance-incremental
  "Preserve the prior anchor during caps and advance separate page and RFC continuations."
  ([cursor messages errors updated-at]
   (advance-incremental cursor messages errors updated-at {}))
  ([cursor messages errors updated-at {:keys [next-page page-complete?]}]
   (let [capped? (some #(contains? #{"incremental pagination cap reached"
                                     "pagination cap reached"
                                     "Provider pagination page cap reached"}
                                   (:error %))
                       errors)
         newest (->> messages
                     (filter #(and (string? (:message-id %))
                                   (not (str/blank? (:message-id %)))
                                   (:sent-at %)))
                     (sort-by :sent-at #(compare %2 %1))
                     first)
         continuation (rfc-anchor messages)
         prior-continuation (some-> (:incremental-continuation-message-id cursor) str str/trim not-empty)
         resume-page (some-> next-page str str/trim not-empty)]
     (cond
       (seq (remove #(contains? #{"incremental pagination cap reached"
                                  "pagination cap reached"
                                  "Provider pagination page cap reached"}
                                (:error %))
                    errors)) cursor
       (and capped? (false? page-complete?)
            (not continuation) (not prior-continuation)) cursor
       capped? (cond-> (assoc cursor :incremental-updated-at updated-at)
                 continuation (assoc :incremental-continuation-message-id (:message-id continuation)
                                     :incremental-continuation-sent-at (:sent-at continuation))
                 (and newest (not (:incremental-pending-message-id cursor)))
                 (assoc :incremental-pending-message-id (:message-id newest)
                        :incremental-pending-sent-at (:sent-at newest))
                 resume-page (assoc :next-page resume-page :page-complete? (true? page-complete?)))
       :else (let [anchor (if-let [pending-id (:incremental-pending-message-id cursor)]
                            {:message-id pending-id :sent-at (:incremental-pending-sent-at cursor)}
                            newest)]
               (cond-> (assoc cursor :incremental-updated-at updated-at)
                 anchor (assoc :incremental-last-message-id (:message-id anchor)
                               :incremental-last-sent-at (:sent-at anchor))
                 true (dissoc :incremental-continuation-message-id :incremental-continuation-sent-at
                              :incremental-pending-message-id :incremental-pending-sent-at
                              :next-page :page-complete?)))))))
