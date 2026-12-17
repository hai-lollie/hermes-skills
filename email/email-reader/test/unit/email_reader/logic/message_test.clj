(ns email-reader.logic.message-test
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [email-reader.logic.message :as message]
            [matcher-combinators.matchers :as m]
            [matcher-combinators.test]))

(def ^:private proton {:id :proton :mailbox "All Mail"})

(def ^:private himalaya-read
  (json/read-str (slurp (io/resource "email_reader/himalaya/message-read.json")) :key-fn keyword))

(def ^:private himalaya-envelope
  (select-keys himalaya-read [:id :messageId :inReplyTo :flags :subject :from :to :date :size :hasAttachment]))

(deftest canonical-message-from-a-himalaya-read-test
  (testing "one himalaya read becomes one provider-neutral message"
    (is (match? (m/equals
                 {:provider :proton
                  :mailbox "All Mail"
                  :envelope-id "4242"
                  :message-id "<synthetic-reply@example.invalid>"
                  :thread-id nil
                  :in-reply-to ["<synthetic-original@example.invalid>"]
                  :references ["<synthetic-original@example.invalid>"]
                  :sent-at "2026-12-01T12:00:00Z"
                  :from {:name "Synthetic Shop" :email "shop@example.invalid"}
                  :to [{:name nil :email "owner@example.invalid"}]
                  :cc [{:name "Helper" :email "helper@example.invalid"}]
                  :subject "Re: Synthetic order 0001"
                  :headers {"list-id" "<orders.example.invalid>"
                            "list-unsubscribe" "<https://example.invalid/unsubscribe>"
                            "precedence" "bulk"
                            "references" ["<synthetic-original@example.invalid>"]
                            "in-reply-to" ["<synthetic-original@example.invalid>"]
                            "message-id" "<synthetic-reply@example.invalid>"}
                  :flags [{:raw "\\Seen" :iana "seen"}]
                  :has-attachment true
                  :text "Your synthetic order shipped."
                  :html "<p>Your synthetic order shipped.</p>"
                  :body nil
                  :parts [{:id "1" :role "body" :mime "text/plain" :filename nil :size 30}
                          {:id "2" :role "attachment" :mime "application/pdf"
                           :filename "synthetic-invoice.pdf" :size 1024}]})
                (message/canonical-message proton himalaya-envelope himalaya-read)))))

(deftest canonical-message-from-a-command-provider-test
  (testing "kebab-case command output keeps its identities, thread and fallback body"
    (is (match? {:provider :archive-command
                 :envelope-id "env-7"
                 :message-id "<synthetic-command@example.invalid>"
                 :thread-id "thread-7"
                 :in-reply-to "<synthetic-parent@example.invalid>"
                 :references "<synthetic-root@example.invalid>"
                 :sent-at "2026-12-02T12:00:00Z"
                 :from {:email "sender@example.invalid"}
                 :to []
                 :cc []
                 :headers {"list-unsubscribe" "<mailto:leave@example.invalid>"
                           "auto-submitted" "auto-generated"}
                 :text nil
                 :html nil
                 :body "Plain fallback body."
                 :parts []}
                (message/canonical-message
                 {:id :archive-command :mailbox "All Mail"}
                 {:id "env-7"}
                 {:message-id "<synthetic-command@example.invalid>"
                  :thread-id "thread-7"
                  :in-reply-to "<synthetic-parent@example.invalid>"
                  :headers {"References" "<synthetic-root@example.invalid>"
                            "List-Unsubscribe" "<mailto:leave@example.invalid>"
                            :Auto-Submitted "auto-generated"}
                  :sent-at "2026-12-02T12:00:00Z"
                  :from {:email "sender@example.invalid"}
                  :body "Plain fallback body."})))))

(deftest canonical-message-sent-at-test
  (testing "the first value that reads as an instant wins, across message and envelope"
    (is (= "2026-12-03T08:00:00Z"
           (:sent-at (message/canonical-message proton
                                                {:date "2026-12-03T08:00:00Z"}
                                                {:date "yesterday"})))))
  (testing "no readable instant leaves the message undated"
    (is (nil? (:sent-at (message/canonical-message proton {:date "soon"} {}))))))

(deftest canonical-message-envelope-fallback-test
  (testing "a read without identities falls back to the search envelope"
    (is (match? {:envelope-id "4242"
                 :message-id "<synthetic-reply@example.invalid>"
                 :subject "Re: Synthetic order 0001"
                 :from {:email "shop@example.invalid"}}
                (message/canonical-message proton himalaya-envelope {:text "Body only."}))))
  (testing "an empty sender list in the read falls back to the envelope sender"
    (is (match? {:from {:email "shop@example.invalid"}}
                (message/canonical-message proton himalaya-envelope {:from [] :text "Body only."})))))

(deftest canonical-message-keeps-explicit-false-test
  (testing "a read that says it has no attachment wins over the envelope"
    (is (false? (:has-attachment (message/canonical-message proton
                                                            {:hasAttachment true}
                                                            {:hasAttachment false}))))))
