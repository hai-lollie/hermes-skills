(ns unanswered-email-follow-up.logic.backfill
  (:require [clojure.string :as str])
  (:import [java.time Duration Instant]))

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
  "Advance a clean chunk, holding a resume envelope when it stopped before a failed read."
  [cursor messages {:keys [history-exhausted? errors updated-at next-page page-complete? resume-envelope-id
                           resume-message-id]}]
  (if (seq errors)
    cursor
    (let [anchor (rfc-anchor messages)
          resume-page (some-> next-page str str/trim not-empty)
          resume-envelope (some-> resume-envelope-id str str/trim not-empty)
          resume-message (some-> resume-message-id str str/trim not-empty)]
      (cond-> (assoc (dissoc cursor :resume-envelope-id :resume-message-id :next-page :page-complete?)
                     :processed-count (+ (:processed-count cursor) (count messages))
                     :updated-at updated-at)
        anchor (assoc :last-message-id (:message-id anchor)
                      :last-sent-at (:sent-at anchor))
        (and resume-page (not history-exhausted?)) (assoc :next-page resume-page
                                                          :page-complete? (true? page-complete?))
        (and resume-envelope (not history-exhausted?)) (assoc :resume-envelope-id resume-envelope)
        (and resume-envelope resume-message (not history-exhausted?)) (assoc :resume-message-id resume-message)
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

(defn retry-missed?
  "True when a page-top resume read on without attempting the message it stopped at."
  [{:keys [stopped-envelope-id stopped-message-id page-complete? resume-envelope-id
           incremental-continuation-envelope-id]}
   {:keys [attempted-ids attempted-message-ids reached-end?]}]
  (let [[marker attempted] (if stopped-envelope-id
                             [stopped-envelope-id attempted-ids]
                             [stopped-message-id attempted-message-ids])]
    (boolean (and marker
                  (true? page-complete?)
                  (nil? resume-envelope-id)
                  (nil? incremental-continuation-envelope-id)
                  (or (seq attempted) reached-end?)
                  (not (some #{marker} attempted))))))

(defn anonymous-page-top-stop?
  "True when a read stopped atop a later page at a message with neither ID to retry."
  [{:keys [stopped? stop-id stop-message-id]} resume]
  (boolean (and stopped? (nil? stop-id) (nil? stop-message-id)
                (some? (:page-token resume)) (true? (:page-complete? resume)))))

(def ^:private stop-markers
  "Cursor keys naming the message a run stopped at, by provider ID or RFC Message-ID."
  [:stopped-envelope-id :stopped-message-id])

(def ^:private stop-bookkeeping
  "Cursor keys that record where runs stopped, which are not reading progress."
  (conj stop-markers :stuck-read))

(defn record-stop
  "Remember the message a run stopped at; a run that read on without stopping forgets it."
  [cursor {:keys [stopped-envelope-id stopped-message-id attempted?]}]
  (cond
    stopped-envelope-id (-> (apply dissoc cursor stop-markers)
                            (assoc :stopped-envelope-id stopped-envelope-id))
    stopped-message-id (-> (apply dissoc cursor stop-markers)
                           (assoc :stopped-message-id stopped-message-id))
    attempted? (apply dissoc cursor stop-markers)
    :else cursor))

(defn advanced?
  "True when a cursor moved, ignoring where runs stopped and which reads they skipped."
  [before after]
  (let [ignored (conj stop-bookkeeping :skipped-read-ids :deferred-skips :skipped-read-at)]
    (not= (apply dissoc before ignored) (apply dissoc after ignored))))

(defn incremental-window-days
  "Days an incremental search spans: the overlap, widened back to the checkpoint's date."
  [overlap-days anchor-sent-at now]
  (let [anchor (try (Instant/parse anchor-sent-at) (catch Exception _ nil))]
    (if anchor
      (max overlap-days (+ 2 (.toDays (Duration/between anchor (Instant/parse now)))))
      overlap-days)))

(defn restart-incremental-pass
  "Forget a lost page continuation and pending checkpoint; restart the pass at page one."
  [cursor]
  (dissoc cursor :incremental-continuation-message-id :incremental-continuation-sent-at
          :incremental-continuation-envelope-id :incremental-continuation-envelope-message-id
          :next-page :page-complete? :incremental-pending-message-id :incremental-pending-sent-at))

(defn advance-incremental
  "Preserve the prior anchor during caps and advance separate page and RFC continuations."
  ([cursor messages errors updated-at]
   (advance-incremental cursor messages errors updated-at {}))
  ([cursor messages errors updated-at {:keys [next-page page-complete? after-envelope-id after-message-id stopped?]}]
   (let [capped? (or (true? stopped?)
                     (some #(contains? #{"incremental pagination cap reached"
                                         "pagination cap reached"
                                         "Provider pagination page cap reached"}
                                       (:error %))
                           errors))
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
                           (some-> after-envelope-id str str/trim not-empty))
         resume-message (when resume-envelope
                          (some-> after-message-id str str/trim not-empty))]
     (cond
       (seq (remove #(contains? #{"incremental pagination cap reached"
                                  "pagination cap reached"
                                  "Provider pagination page cap reached"}
                                (:error %))
                    errors)) cursor
       (and capped? (false? page-complete?) (not resume-envelope)
            (not continuation) (not prior-continuation)) cursor
       capped? (cond-> (assoc (dissoc cursor :incremental-continuation-envelope-message-id)
                              :incremental-updated-at updated-at)
                 continuation (assoc :incremental-continuation-message-id (:message-id continuation)
                                     :incremental-continuation-sent-at (:sent-at continuation))
                 (and newest (not (:incremental-pending-message-id cursor)))
                 (assoc :incremental-pending-message-id (:message-id newest)
                        :incremental-pending-sent-at (:sent-at newest))
                 resume-page (assoc :next-page resume-page :page-complete? (true? page-complete?))
                 resume-envelope (assoc :incremental-continuation-envelope-id resume-envelope
                                        :page-complete? false)
                 resume-message (assoc :incremental-continuation-envelope-message-id resume-message)
                 (not resume-envelope) (dissoc :incremental-continuation-envelope-id))
       :else (let [anchor (if-let [pending-id (:incremental-pending-message-id cursor)]
                            {:message-id pending-id :sent-at (:incremental-pending-sent-at cursor)}
                            newest)]
               (cond-> (assoc cursor :incremental-updated-at updated-at)
                 anchor (assoc :incremental-last-message-id (:message-id anchor)
                               :incremental-last-sent-at (:sent-at anchor))
                 true (dissoc :incremental-continuation-message-id :incremental-continuation-sent-at
                              :incremental-continuation-envelope-id :incremental-continuation-envelope-message-id
                              :incremental-pending-message-id :incremental-pending-sent-at
                              :next-page :page-complete?)))))))

(defn- page-key
  "The key of the page that listed a skipped envelope; the first page has no token."
  [{:keys [page-token]}]
  (or page-token :first-page))

(defn- unidentified-pages
  "How many envelopes without an ID each listed page skipped in one reading."
  [skipped]
  (frequencies (map page-key skipped)))

(defn- unidentified-total
  "The ID-less skips a cursor records: its earlier highest total or its current pass."
  [{:keys [skipped-unidentified-count skipped-unidentified-pages]}]
  (max (or skipped-unidentified-count 0) (reduce + 0 (vals skipped-unidentified-pages))))

(defn record-skipped-envelopes
  "Track a mailbox's skips: IDs until read, ID-less ones once per page of each pass."
  [cursor earlier skipped read-ids {:keys [pass restarting?]}]
  (let [present (fn [id] (some-> id str str/trim not-empty))
        identified (keep (comp present :envelope-id) skipped)
        still-skipped (->> (into (set (:skipped-envelope-ids earlier)) identified)
                           (remove (set (keep present read-ids)))
                           sort
                           vec)
        reading-pages (unidentified-pages (remove (comp present :envelope-id) skipped))
        backfill? (= :backfill pass)
        pass-pages (cond->> (:skipped-unidentified-pages earlier)
                     backfill? (merge-with max reading-pages))
        floor (max (or (:skipped-unidentified-count earlier) 0)
                   (if backfill? 0 (reduce + 0 (vals reading-pages))))
        recorded {:skipped-unidentified-count floor :skipped-unidentified-pages pass-pages}
        highest (if restarting? (unidentified-total recorded) floor)
        kept-pages (when-not restarting? pass-pages)]
    (cond-> (dissoc cursor :skipped-envelope-ids :skipped-unidentified-count :skipped-unidentified-pages)
      (seq still-skipped) (assoc :skipped-envelope-ids still-skipped)
      (pos? highest) (assoc :skipped-unidentified-count highest)
      (seq kept-pages) (assoc :skipped-unidentified-pages kept-pages))))

(defn skipped-envelope-count
  "How many envelopes a mailbox cursor still skips, with or without an ID."
  [cursor]
  (+ (count (:skipped-envelope-ids cursor)) (unidentified-total cursor)))

(defn skip-stuck-read?
  "True when a stop has stuck for the run limit in a row, or its message was skipped before."
  [{:keys [stuck-read skipped-read-ids]} identity limit]
  (let [runs (if (= identity (:identity stuck-read)) (inc (:runs stuck-read 0)) 1)]
    (boolean (and limit identity
                  (or (>= runs limit) (some #{identity} skipped-read-ids))))))

(defn track-stuck-reads
  "Count a counted stop's runs in a row and keep skipped and deferred reads until read."
  [cursor earlier {:keys [stop skipped read-identities deferred at]}]
  (let [stuck (:stuck-read earlier)
        read? (set read-identities)
        kept (->> (into (set (:skipped-read-ids earlier)) skipped)
                  (remove read?)
                  sort
                  vec)
        next-deferred (->> (concat (when (empty? read-identities) (:deferred-skips earlier)) deferred)
                           distinct
                           (remove read?)
                           vec)
        next-stuck (cond
                     stop {:identity stop
                           :runs (if (= stop (:identity stuck)) (inc (:runs stuck 0)) 1)}
                     (some #{(:identity stuck)} skipped) nil
                     (read? (:identity stuck)) nil
                     :else stuck)
        times (into {}
                    (keep (fn [identity]
                            (when-let [at (get-in earlier [:skipped-read-at identity] at)]
                              [identity at])))
                    kept)]
    (cond-> (dissoc cursor :stuck-read :skipped-read-ids :deferred-skips :skipped-read-at)
      next-stuck (assoc :stuck-read next-stuck)
      (seq kept) (assoc :skipped-read-ids kept)
      (seq times) (assoc :skipped-read-at times)
      (seq next-deferred) (assoc :deferred-skips next-deferred))))

(defn- parsed-instant
  "The instant an ISO timestamp names, or nil when it is missing or unreadable."
  [text]
  (try (Instant/parse text) (catch Exception _ nil)))

(defn- older-than-days?
  "True when more than the given days passed between two instants, without overflowing."
  [^Instant at ^Instant now days]
  (let [elapsed (Duration/between at now)]
    (and (<= days (.toDays elapsed))
         (pos? (.compareTo elapsed (Duration/ofDays days))))))

(defn expire-skipped-reads
  "Drop skip records older than the expiry, timing untimed ones now; count those dropped."
  [cursor now expiry-days]
  (let [skipped (:skipped-read-ids cursor)
        times (into {}
                    (map (fn [identity]
                           (let [at (get-in cursor [:skipped-read-at identity])]
                             [identity (if (parsed-instant at) at now)])))
                    skipped)
        expired? (fn [identity]
                   (boolean (and expiry-days
                                 (older-than-days? (parsed-instant (times identity)) (Instant/parse now)
                                                   expiry-days))))
        expired (set (filter expired? skipped))
        kept (filterv (complement expired) skipped)
        deferred (filterv (complement expired) (:deferred-skips cursor))]
    {:expired (count expired)
     :cursor (cond-> (dissoc cursor :skipped-read-ids :skipped-read-at :deferred-skips)
               (expired (:identity (:stuck-read cursor))) (dissoc :stuck-read)
               (seq kept) (assoc :skipped-read-ids kept :skipped-read-at (select-keys times kept))
               (seq deferred) (assoc :deferred-skips deferred))}))

(defn skipped-read-count
  "How many messages a mailbox cursor skipped after their reads stayed stuck."
  [cursor]
  (count (:skipped-read-ids cursor)))

(defn skipped-envelope-notes
  "Coverage notes counting the envelopes and messages each listed mailbox still skips."
  [cursors cursor-keys]
  (into []
        (mapcat (fn [[provider :as cursor-key]]
                  (let [cursor (get cursors cursor-key)
                        undecodable (skipped-envelope-count cursor)
                        unreadable (skipped-read-count cursor)]
                    (cond-> []
                      (pos? undecodable)
                      (conj {:provider provider :note "Undecodable envelopes skipped" :count undecodable})
                      (pos? unreadable)
                      (conj {:provider provider :note "Unreadable messages skipped" :count unreadable})))))
        cursor-keys))
