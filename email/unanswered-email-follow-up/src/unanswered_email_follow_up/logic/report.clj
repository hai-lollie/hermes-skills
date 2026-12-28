(ns unanswered-email-follow-up.logic.report
  (:require [unanswered-email-follow-up.logic.mail :as mail])
  (:import [java.nio.charset StandardCharsets]
           [java.time Duration Instant]
           [java.util UUID]))

(def ^:private candidate-fields
  [:thread-id :subject :summary :reply-context :language :reply-suggestion :carried-over?
   :latest-evidence :provider-fingerprint :latest-sent-at])

(defn- public-thread-id
  "Derive or preserve an opaque stable thread identity without addresses."
  [thread-id]
  (cond
    (nil? thread-id) nil
    (and (string? thread-id) (re-matches #"thread-[0-9a-f-]{36}" thread-id)) thread-id
    :else (str "thread-" (UUID/nameUUIDFromBytes
                          (.getBytes (pr-str thread-id) StandardCharsets/UTF_8)))))

(defn- snapshot
  "Keep public candidate fields without participants or source messages."
  [candidate]
  (-> (select-keys candidate candidate-fields)
      (update :thread-id public-thread-id)
      (assoc :reply-suggestion nil)))

(defn- public-candidate
  "Redact public content and keep drafting context in private state."
  [candidate]
  (-> (snapshot candidate)
      (dissoc :reply-context :latest-evidence :provider-fingerprint :latest-sent-at)
      (update :subject mail/redact-private-text)
      (update :summary mail/redact-private-text)))

(defn- public-coverage
  "Summarize failures without disclosing individual envelope identities."
  [coverage]
  (let [failures (mapv (fn [[[provider error] entries]]
                         {:provider provider :error (mail/redact-private-text error) :count (count entries)})
                       (group-by (juxt :provider :error) (:errors coverage)))]
    (cond-> {:complete? (:complete? coverage)
             :error-count (count (:errors coverage))
             :failures failures}
      (seq (:notes coverage)) (assoc :notes (:notes coverage))
      (seq (:backfill coverage)) (assoc :backfill (:backfill coverage)))))

(defn- latest-instant
  "When a candidate's latest message was sent, or nil when that is unknown."
  [{:keys [latest-sent-at]}]
  (try (Instant/parse latest-sent-at) (catch Exception _ nil)))

(defn- older-than?
  "True when a candidate's latest message is known and older than the cutoff instant."
  [cutoff candidate]
  (boolean (some-> (latest-instant candidate) (.isBefore cutoff))))

(defn public-report
  "Redact a pending report for output, hiding candidates older than an optional maximum age."
  ([pending]
   (public-report pending {}))
  ([pending {:keys [now max-age-days]}]
   (if-let [follow-up (:follow-up pending)]
     (let [cutoff (when max-age-days (.minus (Instant/parse now) (Duration/ofDays max-age-days)))
           old? (if cutoff #(older-than? cutoff %) (constantly false))
           visible (vec (remove old? (:candidates follow-up)))]
       (assoc pending :follow-up
              (cond-> (assoc follow-up :candidates (mapv public-candidate visible))
                (contains? follow-up :coverage)
                (assoc :coverage (public-coverage (:coverage follow-up)))
                cutoff (assoc :hidden-older-count (- (count (:candidates follow-up)) (count visible))
                              :report-max-age-days max-age-days))))
     pending)))

(defn- partial-history-candidates
  "Fresh candidates and same-configuration earlier ones still unread, oldest first."
  [earlier-candidates fresh-snapshots read-evidence fingerprint]
  (let [unread (into []
                     (comp (map snapshot)
                           (filter #(= fingerprint (:provider-fingerprint %)))
                           (remove #(some-> (:latest-evidence %) read-evidence))
                           (map #(assoc % :carried-over? true)))
                     earlier-candidates)
        held-threads (set (map :thread-id unread))]
    (->> (concat (remove #(contains? held-threads (:thread-id %)) fresh-snapshots) unread)
         (sort-by latest-instant)
         vec)))

(defn record-follow-ups
  "Refresh complete or partial-history results; preserve candidates across coverage gaps."
  ([state candidates scanned-at]
   (record-follow-ups state candidates scanned-at {}))
  ([state candidates scanned-at {:keys [read-evidence]}]
   (let [coverage (:coverage state)
         fingerprint (:provider-fingerprint coverage)
         incomplete? (false? (:complete? coverage))
         partial-history? (and incomplete? (empty? (:errors coverage)))
         failed? (and incomplete? (not partial-history?))
         existing-report (get-in state [:pending :follow-up])
         fresh (mapv #(assoc (snapshot %) :provider-fingerprint fingerprint) candidates)
         snapshots (cond
                     failed? (mapv snapshot (:candidates existing-report))
                     partial-history? (partial-history-candidates (:candidates existing-report) fresh
                                                                  (set read-evidence) fingerprint)
                     :else fresh)
         threads (into {} (map (fn [candidate] [(:thread-id candidate) candidate]) snapshots))
         next-report (cond
                       failed? (if existing-report
                                 (let [refreshed (assoc existing-report :candidates snapshots :coverage coverage)]
                                   (if (= (public-report {:follow-up existing-report})
                                          (public-report {:follow-up refreshed}))
                                     refreshed
                                     (assoc refreshed :report-id scanned-at :created-at scanned-at)))
                                 {:report-id scanned-at
                                  :candidates []
                                  :created-at scanned-at
                                  :coverage coverage})
                       partial-history? {:report-id scanned-at
                                         :candidates snapshots
                                         :created-at scanned-at
                                         :partial-history? true
                                         :coverage coverage}
                       (seq snapshots) {:report-id scanned-at
                                        :candidates snapshots
                                        :created-at scanned-at}
                       :else nil)]
     (cond-> (assoc state :version 1 :threads threads)
       next-report (assoc :pending {:follow-up next-report})
       (nil? next-report) (assoc :pending {})))))

(defn acknowledge-report
  "Clear only the current follow-up report with a matching report ID."
  [state report-id acknowledged-at]
  (let [current-report-id (get-in state [:pending :follow-up :report-id])]
    (when (or (nil? current-report-id) (not= report-id current-report-id))
      (throw (ex-info "Report acknowledgement does not match the pending report"
                      {:expected-report-id current-report-id :report-id report-id})))
    (assoc state :pending {} :last-report-at acknowledged-at)))
