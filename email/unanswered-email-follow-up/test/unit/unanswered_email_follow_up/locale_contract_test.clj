(ns unanswered-email-follow-up.locale-contract-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [unanswered-email-follow-up.logic.follow-up :as follow-up]))

(def ^:private shipped-locales
  (mapv #(edn/read-string (slurp %))
        ["src/unanswered_email_follow_up/en_us.edn"
         "src/unanswered_email_follow_up/pt_br.edn"]))

(deftest shipped-locales-cover-transactions-without-canned-commitments-test
  (doseq [locale shipped-locales]
    (is (seq (:transactional-subject-patterns locale)) (:locale locale))
    (is (nil? (:reply-suggestion locale)) (:locale locale)))
  (let [receipt {:message-id "receipt"
                 :thread-id "receipt-thread"
                 :direction :incoming
                 :sent-at "2026-12-01T12:00:00Z"
                 :subject "Payment Acknowledgment"
                 :from {:email "billing@example.com"}
                 :body "Questions? Contact us."}
        direct-question {:message-id "question"
                         :thread-id "question-thread"
                         :direction :incoming
                         :sent-at "2026-12-01T12:00:00Z"
                         :subject "Report question"
                         :from {:email "friend@example.com"}
                         :body "Could you send the report?"}]
    (is (empty? (follow-up/candidates shipped-locales [receipt] "2026-12-14T12:00:00Z")))
    (is (match? [{:language "en-US" :reply-suggestion nil}]
                (follow-up/candidates shipped-locales [direct-question]
                                      "2026-12-14T12:00:00Z")))))
