(ns unanswered-email-follow-up.mail-test
  (:require [clojure.test :refer [deftest is]]
            [unanswered-email-follow-up.logic.mail :as mail]))

(def ^:private canonical
  {:provider :proton :mailbox "All Mail" :envelope-id "42"
   :message-id "<root@example.invalid>" :thread-id nil
   :in-reply-to ["<parent@example.invalid>"] :references ["<root@example.invalid>"]
   :sent-at "2026-12-01T12:00:00Z"
   :from {:name "Owner" :email " Owner@Example.invalid "}
   :to [{:email "friend@example.invalid"}] :cc []
   :subject "Report"
   :headers {"list-unsubscribe" "<https://example.invalid/leave>"
             "precedence" "bulk" "x-mailer" "Synthetic" "references" ["<root@example.invalid>"]}
   :flags ["Seen"] :has-attachment false
   :text "Could you review this?" :html "  " :body nil :parts []})

(deftest canonical-reader-message-becomes-a-follow-up-message-test
  (is (= {:provider :proton :mailbox "All Mail" :envelope-id "42"
          :message-id "<root@example.invalid>" :thread-id nil
          :references ["<root@example.invalid>"] :in-reply-to ["<parent@example.invalid>"]
          :sent-at "2026-12-01T12:00:00Z" :direction :outgoing
          :from {:name "Owner" :email " Owner@Example.invalid "}
          :to [{:email "friend@example.invalid"}] :cc []
          :subject "Report"
          :headers {"list-unsubscribe" "<https://example.invalid/leave>" "precedence" "bulk"}
          :flags ["Seen"]
          :body "Could you review this?"}
         (mail/follow-up-message canonical ["owner@example.invalid"])))
  (is (= :incoming (:direction (mail/follow-up-message canonical ["someone@example.invalid"]))))
  (is (= :unknown (:direction (mail/follow-up-message (assoc-in canonical [:from :email] "  ")
                                                      ["owner@example.invalid"]))))
  (is (= "<p>html</p>" (:body (mail/follow-up-message (assoc canonical :html "<p>html</p>") []))))
  (is (= "" (:body (mail/follow-up-message (assoc canonical :text nil) [])))))

(deftest reader-gaps-become-sanitized-coverage-errors-test
  (is (= {:provider :proton :phase :search :gap :search-failed
          :error "Mail command failed for [redacted-email]" :page-token-rejected? true}
         (mail/coverage-error {:provider :proton :gap :search-failed
                               :error "Mail command failed for friend@example.invalid"
                               :page-token-rejected? true})))
  (is (= {:provider :proton :phase :search :gap :search-failed :error "Mail command failed"}
         (mail/coverage-error {:provider :proton :gap :search-failed :error "Mail command failed"})))
  (is (= {:provider :proton :phase :read :gap :message-unreadable :envelope-id "7"
          :error "Mail command failed"}
         (mail/coverage-error {:provider :proton :gap :message-unreadable :envelope-id "7"
                               :error "Mail command failed"})))
  (is (= {:provider :proton :phase :read :gap :envelope-unreadable :envelope-id "8"
          :error "Envelope could not be listed"}
         (mail/coverage-error {:provider :proton :gap :envelope-unreadable :envelope-id "8"})))
  (is (= {:provider :proton :phase :read :gap :envelope-unreadable :envelope-id nil :page-token "4"
          :error "Envelope could not be listed"}
         (mail/coverage-error {:provider :proton :gap :envelope-unreadable :envelope-id nil :page-token "4"})))
  (is (= {:provider :proton :phase :read :gap :envelope-unreadable :envelope-id "8" :page-token nil
          :error "Envelope could not be listed"}
         (mail/coverage-error {:provider :proton :gap :envelope-unreadable :envelope-id "8" :page-token nil})))
  (is (= {:provider :proton :phase :read :gap :message-unreadable :envelope-id "8"
          :error "Mail command failed"}
         (mail/coverage-error {:provider :proton :gap :message-unreadable :envelope-id "8" :page-token "4"
                               :error "Mail command failed"})))
  (is (= {:provider :proton :phase :read :gap :message-unreadable :envelope-id nil
          :message-id "<f@example.invalid>" :error "Mail command failed"}
         (mail/coverage-error {:provider :proton :gap :message-unreadable :envelope-id nil
                               :message-id "<f@example.invalid>" :error "Mail command failed"}))
      "a failed read keeps the Message-ID that identifies it, when the reader names one")
  (doseq [[gap error] {:envelope-cap-reached "pagination cap reached"
                       :page-cap-reached "Provider pagination page cap reached"
                       :stop-anchor-missing "Incremental cursor not found within overlap"
                       :resume-anchor-missing "Resume anchor not found on its page"
                       :page-token-repeated "Provider pagination cursor repeated"
                       :pagination-unsupported "Provider pagination unsupported"
                       :staged-file-kept "staged-file-kept"}]
    (is (= {:provider :gmail :phase :search :gap gap :error error}
           (mail/coverage-error {:provider :gmail :gap gap :message-id "<private@example.invalid>"}))
        (str gap))))

(deftest a-checkpoint-proven-gone-becomes-a-note-test
  (let [gone {:provider :proton :phase :search :gap :stop-anchor-missing
              :error "Incremental cursor not found within overlap"}
        failed-search {:provider :proton :phase :search :gap :search-failed :error "Mail command failed"}]
    (is (= {:errors [failed-search]
            :notes [{:provider :proton
                     :note "Incremental checkpoint no longer found; the pass completed on the history read"
                     :count 1}]}
           (mail/checkpoint-gone-coverage [gone failed-search])))
    (is (= {:errors [failed-search] :notes []} (mail/checkpoint-gone-coverage [failed-search])))))

(deftest a-read-that-stopped-the-pass-becomes-a-note-test
  (let [stopping {:provider :proton :phase :read :gap :message-unreadable :envelope-id "9"
                  :error "Mail command failed"}
        failed-search {:provider :proton :phase :search :gap :search-failed :error "Mail command failed"}]
    (is (= {:errors [failed-search]
            :notes [{:provider :proton :note "Read failed; the next run resumes at it" :count 1}]}
           (mail/stopped-read-coverage [stopping failed-search])))
    (is (= {:errors [failed-search] :notes []} (mail/stopped-read-coverage [failed-search])))))

(deftest undecodable-envelopes-become-notes-and-other-gaps-stay-blocking-test
  (let [skipped (fn [provider envelope-id]
                  {:provider provider :phase :read :gap :envelope-unreadable :envelope-id envelope-id
                   :error "Envelope could not be listed"})
        unreadable {:provider :proton :phase :read :gap :message-unreadable :envelope-id "9"
                    :error "Mail command failed"}
        failed-search {:provider :gmail :phase :search :gap :search-failed :error "Mail command failed"}]
    (is (= {:errors [unreadable failed-search]
            :notes [{:provider :proton :note "Undecodable envelopes skipped" :count 2}
                    {:provider :gmail :note "Undecodable envelopes skipped" :count 1}]}
           (mail/coverage-notes [(skipped :proton "1") unreadable (skipped :gmail "2")
                                 failed-search (skipped :proton "3")])))
    (is (= {:errors [] :notes []} (mail/coverage-notes [])))))
