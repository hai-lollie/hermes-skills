(ns unanswered-email-follow-up.follow-up-store-test
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [unanswered-email-follow-up.logic.follow-up :as follow-up]
            [unanswered-email-follow-up.plugin.config :as config]
            [unanswered-email-follow-up.mail-fixture :as fixture]
            [unanswered-email-follow-up.plugin.follow-up-store :as store]))

(use-fixtures :each fixture/delete-workspaces)

(defn- temporary-directory!
  "Create an isolated test workspace that the fixture deletes afterwards."
  []
  (fixture/workspace! "follow-up-store-test"))

(deftest json-round-trip-restores-direction-keywords-test
  (let [messages-directory (str (temporary-directory!) "/messages")]
    (store/write-messages! messages-directory [{:direction :incoming :message-id "one"}])
    (is (= :incoming (:direction (first (store/read-messages! messages-directory)))))))

(deftest json-round-trip-preserves-automation-headers-test
  (let [messages-directory (str (temporary-directory!) "/messages")
        message {:message-id "one" :provider :test :mailbox "All Mail"
                 :sent-at "2026-12-01T12:00:00Z" :direction :incoming
                 :subject "Report question" :body "Could you send the report?"
                 :from {:email "friend@example.com"} :to [{:email "owner@example.com"}]
                 :headers {"list-unsubscribe" "<https://example.com/leave>"
                           "auto-submitted" "no"}}
        locales (config/load-locales!
                 {:locale-files ["src/unanswered_email_follow_up/en_us.edn"]})]
    (store/write-messages! messages-directory [message])
    (let [messages (store/read-messages! messages-directory)]
      (is (= {"list-unsubscribe" "<https://example.com/leave>"
              "auto-submitted" "no"}
             (:headers (first messages))))
      (is (empty? (follow-up/candidates locales messages "2026-12-14T12:00:00Z"))))))
