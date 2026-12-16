(ns unanswered-email-follow-up.backfill-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [unanswered-email-follow-up.logic.backfill :as backfill]))

(deftest cursor-starts-at-oldest-history-test
  (is (= {:phase :backfill
          :complete? false
          :processed-count 0
          :last-message-id nil
          :last-sent-at nil
          :updated-at nil}
         (backfill/initial-cursor))))

(deftest successful-chunk-advances-the-rfc-cursor-test
  (let [messages [{:message-id "<first@example.invalid>" :sent-at "2020-01-01T00:00:00Z"}
                  {:message-id "<second@example.invalid>" :sent-at "2020-01-02T00:00:00Z"}]]
    (is (= {:phase :backfill
            :complete? false
            :processed-count 2
            :last-message-id "<second@example.invalid>"
            :last-sent-at "2020-01-02T00:00:00Z"
            :updated-at "2026-12-15T23:00:00Z"}
           (backfill/advance-cursor (backfill/initial-cursor) messages
                                    {:history-exhausted? false
                                     :errors []
                                     :updated-at "2026-12-15T23:00:00Z"})))))

(deftest failed-chunk-does-not-advance-the-cursor-test
  (let [cursor (backfill/initial-cursor)]
    (is (= cursor
           (backfill/advance-cursor cursor
                                    [{:message-id "<first@example.invalid>"
                                      :sent-at "2020-01-01T00:00:00Z"}]
                                    {:history-exhausted? true
                                     :errors [{:error "read failed"}]
                                     :updated-at "2026-12-15T23:00:00Z"})))))

(deftest exhausted-history-switches-to-incremental-mode-test
  (is (match? {:phase :incremental
               :complete? true
               :last-message-id "<last@example.invalid>"
               :last-sent-at "2020-01-03T00:00:00Z"}
              (backfill/advance-cursor (backfill/initial-cursor)
                                       [{:message-id "<last@example.invalid>"
                                         :sent-at "2020-01-03T00:00:00Z"}]
                                       {:history-exhausted? true
                                        :errors []
                                        :updated-at "2026-12-15T23:00:00Z"}))))

(deftest messages-without-rfc-ids-never-replace-a-stable-anchor-test
  (let [cursor (assoc (backfill/initial-cursor)
                      :last-message-id "<stable@example.invalid>"
                      :last-sent-at "2020-01-01T00:00:00Z")]
    (is (match? {:processed-count 1
                 :last-message-id "<stable@example.invalid>"
                 :last-sent-at "2020-01-01T00:00:00Z"}
                (backfill/advance-cursor cursor
                                         [{:message-id nil :sent-at "2020-01-02T00:00:00Z"}]
                                         {:history-exhausted? false
                                          :errors []
                                          :updated-at "2026-12-15T23:00:00Z"})))))

(deftest envelopes-after-anchor-selects-only-later-history-test
  (let [envelopes [{:messageId "<one@example.invalid>"}
                   {:messageId "<two@example.invalid>"}
                   {:messageId "<three@example.invalid>"}]]
    (is (match? {:anchor-found? true
                 :envelopes [{:messageId "<three@example.invalid>"}]}
                (backfill/envelopes-after-anchor envelopes "<two@example.invalid>")))
    (is (match? {:anchor-found? false :envelopes []}
                (backfill/envelopes-after-anchor envelopes "<missing@example.invalid>")))
    (is (match? {:anchor-found? true :envelopes envelopes}
                (backfill/envelopes-after-anchor envelopes nil)))))

(deftest incremental-checkpoint-preserves-the-backfill-anchor-test
  (let [cursor (assoc (backfill/initial-cursor)
                      :last-message-id "<backfill@example.invalid>"
                      :last-sent-at "2020-01-01T00:00:00Z"
                      :processed-count 5)
        advanced (backfill/advance-incremental
                  cursor
                  [{:message-id "<older@example.invalid>" :sent-at "2026-12-01T00:00:00Z"}
                   {:message-id "<newer@example.invalid>" :sent-at "2026-12-02T00:00:00Z"}]
                  []
                  "2026-12-15T23:00:00Z")]
    (is (match? {:last-message-id "<backfill@example.invalid>"
                 :last-sent-at "2020-01-01T00:00:00Z"
                 :processed-count 5
                 :incremental-last-message-id "<newer@example.invalid>"
                 :incremental-last-sent-at "2026-12-02T00:00:00Z"
                 :incremental-updated-at "2026-12-15T23:00:00Z"}
                advanced))))

(deftest capped-incremental-prefix-preserves-anchor-and-continuation-test
  (let [cursor (assoc (backfill/initial-cursor)
                      :complete? true :phase :incremental
                      :incremental-last-message-id "<anchor@example.invalid>")
        capped (backfill/advance-incremental
                cursor
                [{:message-id "<new@example.invalid>" :sent-at "2026-12-12T00:00:00Z"}]
                [{:error "incremental pagination cap reached"}]
                "2026-12-12T01:00:00Z")]
    (is (= "<anchor@example.invalid>" (:incremental-last-message-id capped)))
    (is (= "<new@example.invalid>" (:incremental-continuation-message-id capped)))
    (is (= "<new@example.invalid>" (:incremental-pending-message-id capped)))
    (let [completed (backfill/advance-incremental capped [] [] "2026-12-12T02:00:00Z")]
      (is (= "<new@example.invalid>" (:incremental-last-message-id completed)))
      (is (nil? (:incremental-continuation-message-id completed)))
      (is (nil? (:incremental-pending-message-id completed))))))

(deftest failed-incremental-sweep-does-not-advance-its-checkpoint-test
  (let [cursor (backfill/initial-cursor)]
    (is (= cursor
           (backfill/advance-incremental cursor
                                         [{:message-id "<new@example.invalid>"
                                           :sent-at "2026-12-02T00:00:00Z"}]
                                         [{:error "read failed"}]
                                         "2026-12-15T23:00:00Z")))))
