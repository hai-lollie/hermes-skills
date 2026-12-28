(ns unanswered-email-follow-up.report-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [unanswered-email-follow-up.logic.report :as report]))

(def ^:private candidate
  {:thread-id "thread-1"
   :subject "Report question"
   :summary "Could you send the report?"
   :reply-context "Could you send the report?"
   :language "en-US"
   :reply-suggestion "Thanks for your message. I’ll review it and reply soon."
   :latest-message {:message-id "incoming"
                    :thread-id "thread-1"
                    :provider :gmail
                    :mailbox "All Mail"
                    :sent-at "2026-12-01T12:00:00Z"
                    :subject "Report question"
                    :body "Private full body that must not be duplicated"
                    :direction :incoming
                    :from {:name "Friend" :email "friend@example.com"}
                    :to [{:name "Owner" :email "owner@example.com"}]}})

(deftest recurring-scan-refreshes-the-pending-report-and-bounds-context-test
  (let [first-scan (report/record-follow-ups {} [candidate] "2026-12-14T08:00:00Z")
        second-scan (report/record-follow-ups first-scan [candidate] "2026-12-15T08:00:00Z")]
    (is (match? {:pending {:follow-up {:report-id "2026-12-15T08:00:00Z"
                                       :candidates [{:subject "Report question"
                                                     :summary "Could you send the report?"
                                                     :reply-context "Could you send the report?"}]}}}
                second-scan))
    (is (not (re-find #"Private full body" (pr-str second-scan))))))

(deftest recorded-state-names-its-format-version-test
  (is (= 1 (:version (report/record-follow-ups {} [candidate] "2026-12-14T08:00:00Z")))))

(deftest empty-scan-clears-only-the-current-follow-up-report-test
  (let [reported (report/record-follow-ups {} [candidate] "2026-12-14T08:00:00Z")
        next-state (report/record-follow-ups reported [] "2026-12-15T08:00:00Z")]
    (is (empty? (:pending next-state)))))

(deftest acknowledgement-requires-the-current-report-id-test
  (let [reported (report/record-follow-ups {} [candidate] "2026-12-14T08:00:00Z")]
    (is (thrown? clojure.lang.ExceptionInfo
                 (report/acknowledge-report reported "stale-report" "2026-12-14T08:05:00Z")))
    (is (empty? (:pending (report/acknowledge-report reported "2026-12-14T08:00:00Z"
                                                     "2026-12-14T08:05:00Z"))))))

(deftest stored-and-delivered-reports-exclude-all-participant-addresses-test
  (let [state (report/record-follow-ups {}
                                        [(assoc candidate :thread-id
                                                [:conversation :gmail "All Mail" "report question"
                                                 ["friend@example.com" "owner@example.com"]])]
                                        "2026-12-14T08:00:00Z")
        public-output (pr-str (report/public-report (:pending state)))]
    (is (not (re-find #"friend@example.com|owner@example.com" (pr-str state))))
    (is (not (re-find #"friend@example.com|owner@example.com" public-output)))
    (is (not (str/includes? public-output "latest-message")))))

(deftest incomplete-scan-preserves-pending-candidates-and-exposes-coverage-test
  (let [reported (report/record-follow-ups {} [candidate] "2026-12-14T08:00:00Z")
        original-candidates (get-in reported [:pending :follow-up :candidates])
        coverage {:complete? false
                  :errors [{:provider :proton :envelope-id "one" :error "read failed"}]}
        incomplete (report/record-follow-ups (assoc reported :coverage coverage) []
                                             "2026-12-15T08:00:00Z")]
    (is (= original-candidates (get-in incomplete [:pending :follow-up :candidates])))
    (is (= "2026-12-15T08:00:00Z" (get-in incomplete [:pending :follow-up :report-id])))
    (is (= coverage (get-in incomplete [:pending :follow-up :coverage])))))

(deftest unchanged-public-coverage-keeps-the-current-report-id-test
  (let [coverage {:complete? false :errors [{:provider :gmail :error "read failed"}]}
        first-state (report/record-follow-ups {:coverage coverage} [] "2026-12-14T08:00:00Z")
        second-state (report/record-follow-ups (assoc first-state :coverage coverage) []
                                               "2026-12-15T08:00:00Z")]
    (is (= "2026-12-14T08:00:00Z"
           (get-in second-state [:pending :follow-up :report-id])))))

(deftest failed-empty-sweep-still-creates-a-visible-coverage-report-test
  (let [coverage {:complete? false
                  :errors [{:provider :gmail :error "search failed"}]}
        state (report/record-follow-ups {:coverage coverage} [] "2026-12-14T08:00:00Z")]
    (is (= coverage (get-in state [:pending :follow-up :coverage])))
    (is (= [] (get-in state [:pending :follow-up :candidates])))))

(deftest incomplete-scan-redacts-legacy-pending-candidates-test
  (let [legacy {:pending {:follow-up {:report-id "legacy"
                                      :candidates [candidate]}}}
        coverage {:complete? false :errors [{:provider :gmail :error "read failed"}]}
        migrated (report/record-follow-ups (assoc legacy :coverage coverage) []
                                           "2026-12-15T08:00:00Z")]
    (is (not (re-find #"friend@example.com|owner@example.com" (pr-str migrated))))
    (is (not (str/includes? (pr-str migrated) "latest-message")))
    (is (not (str/includes? (pr-str migrated) "I’ll review it and reply soon.")))))

(deftest public-report-omits-private-context-and-envelope-error-ids-test
  (let [pending {:follow-up {:candidates [(assoc candidate :reply-context "Private drafting context")]
                             :coverage {:complete? false
                                        :errors [{:provider :gmail :envelope-id "private-envelope"
                                                  :error "read failed"}]}}}
        output (pr-str (report/public-report pending))]
    (is (not (str/includes? output "Private drafting context")))
    (is (not (str/includes? output "private-envelope")))
    (is (str/includes? output "error-count"))
    (is (str/includes? output "read failed"))))

(deftest public-report-redacts-addresses-in-content-and-errors-test
  (let [pending {:follow-up {:candidates [(assoc candidate
                                                 :subject "For recipient@example.com"
                                                 :summary "Reply to recipient@example.com")]
                             :coverage {:complete? false
                                        :errors [{:provider :gmail
                                                  :error "Read failed for recipient@example.com"}]}}}
        output (pr-str (report/public-report pending))]
    (is (not (str/includes? output "recipient@example.com")))
    (is (str/includes? output "redacted-email"))))

(defn- thread-candidate
  "The shared candidate moved to another thread, with its latest message as evidence."
  [thread-id subject]
  (assoc candidate :thread-id thread-id :subject subject :latest-evidence [:rfc (str "<" thread-id ">")]))

(def ^:private partial-coverage
  "Coverage of a backfill still in progress, with one skipped envelope and no failures."
  {:complete? false :errors []
   :notes [{:provider :proton :note "Undecodable envelopes skipped" :count 1}]
   :backfill [{:provider :proton :processed-count 1000 :complete? false}
              {:provider :gmail :processed-count 382 :complete? true}]})

(deftest partial-history-drops-or-replaces-only-candidates-whose-latest-message-was-read-test
  (let [reported (report/record-follow-ups {:coverage {:complete? true :provider-fingerprint "config-a"}}
                                           [(thread-candidate "thread-answered" "Answered later")
                                            (thread-candidate "thread-unread" "Not read yet")
                                            (thread-candidate "thread-older-read" "Latest not read")]
                                           "2026-12-14T08:00:00Z")
        older (assoc (thread-candidate "thread-older-read" "Older question")
                     :latest-evidence [:rfc "<older@example.invalid>"])
        partial (report/record-follow-ups (assoc reported :coverage (assoc partial-coverage
                                                                           :provider-fingerprint "config-a"))
                                          [(thread-candidate "thread-fresh" "Found in history") older]
                                          "2026-12-15T08:00:00Z"
                                          {:read-evidence #{[:rfc "<thread-answered>"] [:rfc "<thread-fresh>"]
                                                            [:rfc "<older@example.invalid>"]}})
        follow-up (get-in partial [:pending :follow-up])]
    (is (= [["Found in history" nil] ["Not read yet" true] ["Latest not read" true]]
           (mapv (juxt :subject :carried-over?) (:candidates follow-up))))
    (is (= {:report-id "2026-12-15T08:00:00Z" :created-at "2026-12-15T08:00:00Z" :partial-history? true}
           (select-keys follow-up [:report-id :created-at :partial-history?])))
    (is (= #{"config-a"} (set (map :provider-fingerprint (:candidates follow-up)))))
    (is (= 3 (count (:threads partial))))))

(deftest a-candidate-without-evidence-is-always-carried-test
  (let [reported (report/record-follow-ups {:coverage {:complete? true :provider-fingerprint "config-a"}}
                                           [(assoc (thread-candidate "thread-unknown" "No usable IDs")
                                                   :latest-evidence nil)]
                                           "2026-12-14T08:00:00Z")
        carried (get-in (report/record-follow-ups (assoc reported :coverage (assoc partial-coverage
                                                                                  :provider-fingerprint "config-a"))
                                                  [] "2026-12-15T08:00:00Z" {:read-evidence #{nil}})
                        [:pending :follow-up :candidates])]
    (is (= [["No usable IDs" true]] (mapv (juxt :subject :carried-over?) carried)))))

(deftest partial-history-carries-only-candidates-of-the-same-configuration-test
  (let [reported (report/record-follow-ups {:coverage {:complete? true :provider-fingerprint "config-a"}}
                                           [(thread-candidate "thread-removed" "Removed provider")]
                                           "2026-12-14T08:00:00Z")
        carried (fn [fingerprint]
                  (get-in (report/record-follow-ups (assoc reported :coverage (assoc partial-coverage
                                                                                     :provider-fingerprint fingerprint))
                                                    [] "2026-12-15T08:00:00Z" {:read-evidence #{}})
                          [:pending :follow-up :candidates]))]
    (is (= ["Removed provider"] (mapv :subject (carried "config-a"))))
    (is (= [] (carried "config-b")))
    (is (= [] (carried nil)))))

(deftest public-report-omits-private-evidence-and-configuration-test
  (let [state (report/record-follow-ups {:coverage {:complete? true :provider-fingerprint "config-a"}}
                                        [(thread-candidate "thread-1" "Report question")]
                                        "2026-12-14T08:00:00Z")
        output (pr-str (report/public-report (:pending state)))]
    (is (= [:rfc "<thread-1>"] (get-in state [:pending :follow-up :candidates 0 :latest-evidence])))
    (is (not (str/includes? output "latest-evidence")))
    (is (not (str/includes? output "config-a")))))

(deftest partial-history-without-candidates-still-reports-its-progress-test
  (let [state (report/record-follow-ups {:coverage partial-coverage} [] "2026-12-15T08:00:00Z")]
    (is (= {:report-id "2026-12-15T08:00:00Z" :created-at "2026-12-15T08:00:00Z"
            :candidates [] :partial-history? true :coverage partial-coverage}
           (get-in state [:pending :follow-up])))))

(deftest public-report-shows-partial-history-progress-and-carried-candidates-test
  (let [reported (report/record-follow-ups {} [candidate] "2026-12-14T08:00:00Z")
        state (report/record-follow-ups (assoc reported :coverage partial-coverage) [] "2026-12-15T08:00:00Z")
        public (:follow-up (report/public-report (:pending state)))]
    (is (true? (:partial-history? public)))
    (is (= [["Report question" true]] (mapv (juxt :subject :carried-over?) (:candidates public))))
    (is (= {:complete? false :error-count 0 :failures []
            :notes [{:provider :proton :note "Undecodable envelopes skipped" :count 1}]
            :backfill [{:provider :proton :processed-count 1000 :complete? false}
                       {:provider :gmail :processed-count 382 :complete? true}]}
           (:coverage public)))))

(defn- aged-candidate
  "The shared candidate on its own thread, whose latest message was sent at the given time."
  [thread-id subject latest-sent-at]
  (assoc (thread-candidate thread-id subject) :latest-sent-at latest-sent-at))

(def ^:private recency
  "Show only candidates whose latest message is at most 365 days old on 2026-12-15."
  {:now "2026-12-15T08:00:00Z" :max-age-days 365})

(deftest the-public-report-hides-candidates-older-than-the-maximum-age-test
  (let [state (report/record-follow-ups {:coverage {:complete? true :provider-fingerprint "config-a"}}
                                        [(aged-candidate "thread-old" "Last year" "2025-12-14T08:00:00Z")
                                         (aged-candidate "thread-edge" "Exactly a year" "2025-12-15T08:00:00Z")
                                         (aged-candidate "thread-new" "This month" "2026-12-01T08:00:00Z")
                                         (aged-candidate "thread-undated" "No date" nil)]
                                        "2026-12-15T08:00:00Z")
        public (:follow-up (report/public-report (:pending state) recency))]
    (is (= ["Exactly a year" "This month" "No date"] (mapv :subject (:candidates public))))
    (is (= {:hidden-older-count 1 :report-max-age-days 365}
           (select-keys public [:hidden-older-count :report-max-age-days])))
    (is (not-any? :latest-sent-at (:candidates public)))
    (is (= 4 (count (get-in state [:pending :follow-up :candidates]))) "hidden candidates stay stored")
    (is (= "2025-12-14T08:00:00Z" (get-in state [:pending :follow-up :candidates 0 :latest-sent-at])))))

(deftest without-a-maximum-age-the-public-report-shows-every-candidate-test
  (let [state (report/record-follow-ups {} [(aged-candidate "thread-old" "Last year" "2020-01-01T00:00:00Z")]
                                        "2026-12-15T08:00:00Z")]
    (doseq [public [(report/public-report (:pending state))
                    (report/public-report (:pending state) (assoc recency :max-age-days nil))]]
      (is (= ["Last year"] (mapv :subject (get-in public [:follow-up :candidates]))))
      (is (= #{} (set (filter #{:hidden-older-count :report-max-age-days} (keys (:follow-up public)))))))))

(deftest fresh-and-carried-over-candidates-are-listed-together-oldest-first-test
  (let [configured {:complete? true :provider-fingerprint "config-a"}
        reported (report/record-follow-ups {:coverage configured}
                                           [(aged-candidate "thread-offset" "Offset" "2026-12-01T03:00:00+05:00")
                                            (aged-candidate "thread-first" "First" "2026-12-01T00:00:00Z")]
                                           "2026-12-14T08:00:00Z")
        partial (report/record-follow-ups (assoc reported :coverage (merge configured partial-coverage))
                                          [(aged-candidate "thread-fresh" "Fresh" "2026-12-06T00:00:00Z")
                                           (aged-candidate "thread-early" "Early" "2026-11-20T00:00:00Z")]
                                          "2026-12-15T08:00:00Z" {:read-evidence #{}})]
    (is (= ["Early" "Offset" "First" "Fresh"]
           (mapv :subject (get-in partial [:pending :follow-up :candidates]))
           (mapv :subject (get-in (report/public-report (:pending partial)) [:follow-up :candidates]))))))

(deftest carried-over-candidates-are-hidden-by-age-too-test
  (let [reported (report/record-follow-ups {:coverage {:complete? true :provider-fingerprint "config-a"}}
                                           [(aged-candidate "thread-old" "Old carried" "2024-06-01T00:00:00Z")
                                            (aged-candidate "thread-new" "New carried" "2026-11-30T00:00:00Z")]
                                           "2026-12-14T08:00:00Z")
        partial (report/record-follow-ups (assoc reported :coverage (assoc partial-coverage
                                                                           :provider-fingerprint "config-a"))
                                          [] "2026-12-15T08:00:00Z" {:read-evidence #{}})
        public (:follow-up (report/public-report (:pending partial) recency))]
    (is (= [["New carried" true]] (mapv (juxt :subject :carried-over?) (:candidates public))))
    (is (= 1 (:hidden-older-count public)))
    (is (= 2 (count (get-in partial [:pending :follow-up :candidates]))))))
