(ns newsletter-unsubscribe.mail-test
  (:require [clojure.test :refer [deftest is testing]]
            [newsletter-unsubscribe.logic.mail :as mail]))

(def ^:private canonical
  {:provider :gmail
   :mailbox "All Mail"
   :envelope-id "envelope-7"
   :message-id "<message@example.com>"
   :thread-id nil
   :sent-at "2026-12-12T12:00:00Z"
   :from {:name "Example News" :email "news@example.com"}
   :to [{:email "private-recipient@example.com"}]
   :cc []
   :subject "Weekly news"
   :headers {"list-unsubscribe" "<https://example.com/leave>"
             "list-id" "<news.example.com>"
             "precedence" "bulk"
             "references" ["<older@example.com>"]}
   :text "Plain unsubscribe text"
   :html "<a href=\"https://example.com/leave\">Unsubscribe</a>"
   :body "Fallback body"
   :parts []})

(deftest newsletter-message-keeps-only-newsletter-fields-test
  (testing "a canonical message keeps identities, sender, subject, list headers and an HTML-first body"
    (is (= {:provider :gmail
            :mailbox "All Mail"
            :envelope-id "envelope-7"
            :message-id "<message@example.com>"
            :sent-at "2026-12-12T12:00:00Z"
            :from {:name "Example News" :email "news@example.com"}
            :subject "Weekly news"
            :headers {"list-unsubscribe" "<https://example.com/leave>"
                      "list-id" "<news.example.com>"
                      "precedence" "bulk"}
            :body "<a href=\"https://example.com/leave\">Unsubscribe</a>"}
           (mail/newsletter-message canonical)))))

(deftest newsletter-message-without-rfc-id-test
  (testing "an envelope id never masquerades as the RFC Message-ID"
    (is (= {:message-id nil :envelope-id "folder-local-7"}
           (select-keys (mail/newsletter-message (assoc canonical :message-id nil :envelope-id "folder-local-7"))
                        [:message-id :envelope-id])))))

(deftest newsletter-message-body-choice-test
  (testing "a blank HTML body does not hide a nonempty text body"
    (is (= "Plain unsubscribe text" (:body (mail/newsletter-message (assoc canonical :html " "))))))
  (testing "the fallback body is used last, and no body is an empty one"
    (is (= "Fallback body" (:body (mail/newsletter-message (assoc canonical :html nil :text "")))))
    (is (= "" (:body (mail/newsletter-message (assoc canonical :html nil :text nil :body nil)))))))

(deftest newsletter-message-drops-empty-list-headers-test
  (testing "a list header without a value is not unsubscribe evidence, so it is left out"
    (is (= {"list-id" "<news.example.com>"}
           (:headers (mail/newsletter-message (assoc canonical :headers {"list-unsubscribe" nil
                                                                         "list-id" "<news.example.com>"
                                                                         "precedence" nil})))))))
