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
