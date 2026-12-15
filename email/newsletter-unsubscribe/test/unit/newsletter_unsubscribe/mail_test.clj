(ns newsletter-unsubscribe.mail-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [newsletter-unsubscribe.logic.mail :as mail]))

(deftest provider-message-is-normalized-for-newsletter-extraction-test
  (let [provider {:id :gmail :mailbox "All Mail"}
        envelope {:id "envelope-7" :subject "Envelope subject" :date "2026-12-12T12:00:00Z"}
        message {:messageId "<message@example.com>"
                 :subject "Weekly news"
                 :from {:name "Example News" :email "news@example.com"}
                 :headers {"listUnsubscribe" "<https://example.com/leave>"
                           "to" "private-recipient@example.com"}
                 :html "<a href=\"https://example.com/leave\">Unsubscribe</a>"
                 :to [{:email "private-recipient@example.com"}]}]
    (is (match? {:provider :gmail
                 :mailbox "All Mail"
                 :envelope-id "envelope-7"
                 :message-id "<message@example.com>"
                 :sent-at "2026-12-12T12:00:00Z"
                 :subject "Weekly news"
                 :headers {"list-unsubscribe" "<https://example.com/leave>"}
                 :body "<a href=\"https://example.com/leave\">Unsubscribe</a>"}
                (mail/normalize-message provider envelope message)))
    (is (not (contains? (mail/normalize-message provider envelope message) :to)))))

(deftest envelope-id-does-not-masquerade-as-rfc-message-id-test
  (let [normalized (mail/normalize-message {:id :gmail :mailbox "Inbox"}
                                           {:id "folder-local-7" :date "2026-12-12T12:00:00Z"}
                                           {:subject "No RFC ID"})]
    (is (match? {:message-id nil :envelope-id "folder-local-7"} normalized))))

(deftest blank-html-does-not-hide-nonempty-text-body-test
  (let [normalized (mail/normalize-message {:id :gmail :mailbox "Inbox"}
                                           {:id "envelope-8" :date "2026-12-12T12:00:00Z"}
                                           {:html "" :text "Plain unsubscribe text" :body "Fallback body"})]
    (is (= "Plain unsubscribe text" (:body normalized)))))
