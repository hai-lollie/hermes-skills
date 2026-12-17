(ns unanswered-email-follow-up.logic.backfill
  (:require [clojure.string :as str]))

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
        history-exhausted? (-> (assoc :phase :incremental :complete? true)
                               (dissoc :restarted-after-empty-end?))))))

(defn restart-backfill
  "Restart a backfill at page one, keeping whether it already restarted for an empty end."
  [cursor]
  (cond-> (initial-cursor)
    (:restarted-after-empty-end? cursor) (assoc :restarted-after-empty-end? true)))

(defn restart-after-empty-end
  "Restart a backfill at page one once; nil when it already restarted for an empty end."
  [cursor]
  (when-not (:restarted-after-empty-end? cursor)
    (assoc (initial-cursor) :restarted-after-empty-end? true)))

(defn restart-incremental-pass
  "Forget a lost page continuation and pending checkpoint; restart the pass at page one."
  [cursor]
  (dissoc cursor :incremental-continuation-message-id :incremental-continuation-sent-at
          :incremental-continuation-envelope-id :next-page :page-complete?
          :incremental-pending-message-id :incremental-pending-sent-at))

(defn advance-incremental
  "Preserve the prior anchor during caps and advance separate page and RFC continuations."
  ([cursor messages errors updated-at]
   (advance-incremental cursor messages errors updated-at {}))
  ([cursor messages errors updated-at {:keys [next-page page-complete? after-envelope-id]}]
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
         resume-page (some-> next-page str str/trim not-empty)
         resume-envelope (when (false? page-complete?)
                           (some-> after-envelope-id str str/trim not-empty))]
     (cond
       (seq (remove #(contains? #{"incremental pagination cap reached"
                                  "pagination cap reached"
                                  "Provider pagination page cap reached"}
                                (:error %))
                    errors)) cursor
       (and capped? (false? page-complete?) (not resume-envelope)
            (not continuation) (not prior-continuation)) cursor
       capped? (cond-> (assoc cursor :incremental-updated-at updated-at)
                 continuation (assoc :incremental-continuation-message-id (:message-id continuation)
                                     :incremental-continuation-sent-at (:sent-at continuation))
                 (and newest (not (:incremental-pending-message-id cursor)))
                 (assoc :incremental-pending-message-id (:message-id newest)
                        :incremental-pending-sent-at (:sent-at newest))
                 resume-page (assoc :next-page resume-page :page-complete? (true? page-complete?))
                 resume-envelope (assoc :incremental-continuation-envelope-id resume-envelope
                                        :page-complete? false)
                 (not resume-envelope) (dissoc :incremental-continuation-envelope-id))
       :else (let [anchor (if-let [pending-id (:incremental-pending-message-id cursor)]
                            {:message-id pending-id :sent-at (:incremental-pending-sent-at cursor)}
                            newest)]
               (cond-> (assoc cursor :incremental-updated-at updated-at)
                 anchor (assoc :incremental-last-message-id (:message-id anchor)
                               :incremental-last-sent-at (:sent-at anchor))
                 true (dissoc :incremental-continuation-message-id :incremental-continuation-sent-at
                              :incremental-continuation-envelope-id
                              :incremental-pending-message-id :incremental-pending-sent-at
                              :next-page :page-complete?)))))))

(defn record-skipped-envelopes
  "Track a mailbox's skips: IDs until read, ID-less ones as the most any one pass saw."
  [cursor earlier skipped-ids read-ids {:keys [pass restarting?]}]
  (let [present (fn [id] (some-> id str str/trim not-empty))
        identified (keep present skipped-ids)
        still-skipped (->> (into (set (:skipped-envelope-ids earlier)) identified)
                           (remove (set (keep present read-ids)))
                           sort
                           vec)
        unidentified (- (count skipped-ids) (count identified))
        backfill? (= :backfill pass)
        pass-count (if backfill?
                     (+ (:skipped-unidentified-pass earlier 0) unidentified)
                     unidentified)
        highest (max (:skipped-unidentified-count earlier 0) pass-count)
        kept-pass (cond (not backfill?) (:skipped-unidentified-pass earlier 0)
                        restarting? 0
                        :else pass-count)]
    (cond-> (dissoc cursor :skipped-envelope-ids :skipped-unidentified-count :skipped-unidentified-pass)
      (seq still-skipped) (assoc :skipped-envelope-ids still-skipped)
      (pos? highest) (assoc :skipped-unidentified-count highest)
      (pos? kept-pass) (assoc :skipped-unidentified-pass kept-pass))))

(defn skipped-envelope-count
  "How many envelopes a mailbox cursor still skips, with or without an ID."
  [cursor]
  (+ (count (:skipped-envelope-ids cursor)) (:skipped-unidentified-count cursor 0)))

(defn skipped-envelope-notes
  "Coverage notes counting the envelopes each listed mailbox cursor still skips."
  [cursors cursor-keys]
  (into []
        (keep (fn [[provider :as cursor-key]]
                (let [skipped (skipped-envelope-count (get cursors cursor-key))]
                  (when (pos? skipped)
                    {:provider provider :note "Undecodable envelopes skipped" :count skipped}))))
        cursor-keys))
