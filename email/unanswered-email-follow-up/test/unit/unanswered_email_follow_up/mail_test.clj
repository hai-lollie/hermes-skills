(ns unanswered-email-follow-up.mail-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [unanswered-email-follow-up.logic.mail :as mail]))

(def ^:private provider
  {:id :gmail :mailbox "All Mail"})

(def ^:private own-addresses
  ["owner@example.com"])

(deftest own-address-and-provider-fields-determine-direction-test
  (let [envelope {:id "envelope-1" :date "2026-12-01T12:00:00Z" :subject "Report"}
        message {:messageId "<root@example.com>"
                 :threadId "thread-native-1"
                 :from [{:name "Owner" :email "owner@example.com"}]
                 :to [{:name "Friend" :email "friend@example.com"}]
                 :headers {"listUnsubscribe" "<https://example.com/leave>"
                           "precedence" "bulk"
                           "to" "private-recipient@example.com"}
                 :html ""
                 :text "Could you review this?"
                 :references ["<root@example.com>"]}]
    (is (match? {:provider :gmail
                 :mailbox "All Mail"
                 :envelope-id "envelope-1"
                 :message-id "<root@example.com>"
                 :thread-id "thread-native-1"
                 :direction :outgoing
                 :sent-at "2026-12-01T12:00:00Z"
                 :subject "Report"
                 :references ["<root@example.com>"]
                 :headers {"list-unsubscribe" "<https://example.com/leave>"
                           "precedence" "bulk"}
                 :body "Could you review this?"}
                (mail/normalize-message provider envelope message own-addresses)))
    (is (not (contains? (mail/normalize-message provider envelope message own-addresses) :autoSubmitted)))))

(deftest incoming-message-and-envelope-fallbacks-are-normalized-test
  (let [envelope {:id "envelope-2" :date "2026-12-02T12:00:00Z" :subject "Re: Report"
                  :from {:name "Friend" :email "friend@example.com"}}
        message {:from [{:name "Friend" :email "friend@example.com"}]
                 :to [{:name "Owner" :email "owner@example.com"}]
                 :inReplyTo ["<root@example.com>"]
                 :body "I see your point."}]
    (is (match? {:envelope-id "envelope-2"
                 :message-id nil
                 :direction :incoming
                 :in-reply-to ["<root@example.com>"]
                 :body "I see your point."}
                (mail/normalize-message provider envelope message own-addresses)))))

(deftest envelope-rfc-message-id-is-used-when-payload-omits-it-test
  (doseq [envelope-key [:messageId :message-id]]
    (let [normalized (mail/normalize-message
                      provider
                      {:id "envelope-rfc" envelope-key "<envelope-only@example.invalid>"
                       :date "2026-12-02T12:00:00Z"}
                      {:from {:email "friend@example.invalid"} :body "Could you review this?"}
                      ["owner@example.invalid"])]
      (is (= "<envelope-only@example.invalid>" (:message-id normalized))
          (str envelope-key)))))

(deftest blank-payload-rfc-id-falls-back-to-envelope-test
  (doseq [payload-id ["" "   "]]
    (let [normalized (mail/normalize-message
                      provider
                      {:id "envelope-rfc" :message-id "<envelope@example.invalid>"
                       :date "2026-12-02T12:00:00Z"}
                      {:messageId payload-id :from {:email "friend@example.invalid"}}
                      ["owner@example.invalid"])]
      (is (= "<envelope@example.invalid>" (:message-id normalized)) (pr-str payload-id)))))

(deftest blank-sender-is-unknown-rather-than-incoming-test
  (let [normalized (mail/normalize-message provider {:id "one"}
                                           {:from {:name "Unknown" :email "  "}}
                                           own-addresses)]
    (is (= :unknown (:direction normalized)))))

(deftest rfc-header-names-are-matched-case-insensitively-test
  (let [normalized (mail/normalize-message provider {:id "one"}
                                           {:from {:email "friend@example.com"}
                                            :headers {"In-Reply-To" ["root"]
                                                      "References" ["root"]}}
                                           own-addresses)]
    (is (= ["root"] (:in-reply-to normalized)))
    (is (= ["root"] (:references normalized)))))

(deftest invalid-payload-date-falls-back-to-envelope-date-test
  (let [normalized (mail/normalize-message provider
                                           {:id "one" :date "2026-12-01T12:00:00Z"}
                                           {:date "not-a-date" :from {:email "friend@example.com"}}
                                           own-addresses)]
    (is (= "2026-12-01T12:00:00Z" (:sent-at normalized)))))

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
