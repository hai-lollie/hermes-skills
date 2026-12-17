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
  "The shared candidate moved to another thread."
  [thread-id subject]
  (assoc candidate :thread-id thread-id :subject subject))

(def ^:private partial-coverage
  "Coverage of a backfill still in progress, with one skipped envelope and no failures."
  {:complete? false :errors []
   :notes [{:provider :proton :note "Undecodable envelopes skipped" :count 1}]
   :backfill [{:provider :proton :processed-count 1000 :complete? false}
              {:provider :gmail :processed-count 382 :complete? true}]})

(deftest partial-history-refreshes-read-threads-and-carries-unread-ones-test
  (let [reported (report/record-follow-ups {} [(thread-candidate "thread-answered" "Answered later")
                                               (thread-candidate "thread-unread" "Not read yet")]
                                           "2026-12-14T08:00:00Z")
        partial (report/record-follow-ups (assoc reported :coverage partial-coverage)
                                          [(thread-candidate "thread-fresh" "Found in history")]
                                          "2026-12-15T08:00:00Z"
                                          {:read-thread-ids #{"thread-answered" "thread-fresh"}})
        follow-up (get-in partial [:pending :follow-up])]
    (is (= [["Found in history" nil] ["Not read yet" true]]
           (mapv (juxt :subject :carried-over?) (:candidates follow-up))))
    (is (= {:report-id "2026-12-15T08:00:00Z" :created-at "2026-12-15T08:00:00Z"
            :partial-history? true :coverage partial-coverage}
           (select-keys follow-up [:report-id :created-at :partial-history? :coverage])))
    (is (= 2 (count (:threads partial))))))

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
