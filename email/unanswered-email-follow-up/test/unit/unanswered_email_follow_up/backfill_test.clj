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

(deftest capped-incremental-prefix-separates-newest-checkpoint-from-page-continuation-test
  (let [cursor (assoc (backfill/initial-cursor)
                      :complete? true :phase :incremental
                      :incremental-last-message-id "<anchor@example.invalid>")
        capped (backfill/advance-incremental
                cursor
                [{:message-id "<newest@example.invalid>" :sent-at "2026-12-12T00:00:00Z"}
                 {:message-id "<last-collected@example.invalid>" :sent-at "2026-12-11T00:00:00Z"}]
                [{:error "incremental pagination cap reached"}]
                "2026-12-12T01:00:00Z"
                {:next-page "2" :page-complete? false})]
    (is (= {:incremental-last-message-id "<anchor@example.invalid>"
            :incremental-pending-message-id "<newest@example.invalid>"
            :incremental-pending-sent-at "2026-12-12T00:00:00Z"
            :incremental-continuation-message-id "<last-collected@example.invalid>"
            :incremental-continuation-sent-at "2026-12-11T00:00:00Z"
            :next-page "2"
            :page-complete? false}
           (select-keys capped [:incremental-last-message-id
                                :incremental-pending-message-id :incremental-pending-sent-at
                                :incremental-continuation-message-id :incremental-continuation-sent-at
                                :next-page :page-complete?])))))

(deftest unfinished-incremental-page-without-rfc-continuation-retains-checkpoint-test
  (let [cursor (assoc (backfill/initial-cursor)
                      :complete? true :phase :incremental
                      :incremental-last-message-id "<anchor@example.invalid>"
                      :incremental-updated-at "2026-12-12T00:00:00Z")]
    (is (= cursor
           (backfill/advance-incremental
            cursor []
            [{:error "incremental pagination cap reached"}]
            "2026-12-12T01:00:00Z"
            {:next-page "2" :page-complete? false})))))

(deftest failed-incremental-sweep-does-not-advance-its-checkpoint-test
  (let [cursor (backfill/initial-cursor)]
    (is (= cursor
           (backfill/advance-incremental cursor
                                         [{:message-id "<new@example.invalid>"
                                           :sent-at "2026-12-02T00:00:00Z"}]
                                         [{:error "read failed"}]
                                         "2026-12-15T23:00:00Z")))))

(deftest incremental-pending-checkpoint-requires-a-usable-rfc-message-test
  (let [advanced (backfill/advance-incremental
                  (backfill/initial-cursor)
                  [{:message-id " " :sent-at "2026-12-13T00:00:00Z"}
                   {:message-id "<valid@example.invalid>" :sent-at "2026-12-12T00:00:00Z"}]
                  [{:error "incremental pagination cap reached"}]
                  "2026-12-13T01:00:00Z")]
    (is (= "<valid@example.invalid>" (:incremental-pending-message-id advanced)))
    (is (= "<valid@example.invalid>" (:incremental-continuation-message-id advanced)))))

(deftest later-capped-prefix-does-not-replace-the-original-pending-checkpoint-test
  (let [cursor (assoc (backfill/initial-cursor)
                      :incremental-pending-message-id "<first-pending@example.invalid>"
                      :incremental-pending-sent-at "2026-12-12T00:00:00Z")
        advanced (backfill/advance-incremental
                  cursor
                  [{:message-id "<later-newest@example.invalid>" :sent-at "2026-12-13T00:00:00Z"}]
                  [{:error "incremental pagination cap reached"}]
                  "2026-12-13T01:00:00Z")]
    (is (= "<first-pending@example.invalid>" (:incremental-pending-message-id advanced)))
    (is (= "<later-newest@example.invalid>" (:incremental-continuation-message-id advanced)))))

(deftest legacy-fingerprint-is-adopted-once-and-other-states-are-kept-test
  (let [cursors {[:proton "All Mail"] {:phase :backfill :next-page "3" :processed-count 200}}
        stored {:version 1 :fingerprint "legacy" :collection-id "backfill-legacy" :cursors cursors}]
    (is (= {:version 1 :fingerprint "current" :collection-id "backfill-legacy" :cursors cursors}
           (backfill/adopt-legacy-fingerprint stored "current" "legacy")))
    (is (= (assoc stored :fingerprint "current")
           (backfill/adopt-legacy-fingerprint (assoc stored :fingerprint "current") "current" "legacy")))
    (is (= (assoc stored :fingerprint "unrelated")
           (backfill/adopt-legacy-fingerprint (assoc stored :fingerprint "unrelated") "current" "legacy")))
    (is (nil? (backfill/adopt-legacy-fingerprint nil "current" "legacy")))))

(deftest unfinished-first-page-without-rfc-continuation-retains-checkpoint-test
  (let [cursor (assoc (backfill/initial-cursor)
                      :complete? true :phase :incremental
                      :incremental-last-message-id "<anchor@example.invalid>"
                      :incremental-updated-at "2026-12-12T00:00:00Z")]
    (is (= cursor
           (backfill/advance-incremental
            cursor []
            [{:error "pagination cap reached"}]
            "2026-12-12T01:00:00Z"
            {:next-page nil :page-complete? false})))))

(deftest lost-continuation-anchor-restarts-the-incremental-pass-at-page-one-test
  (let [cursor (assoc (backfill/initial-cursor)
                      :complete? true :phase :incremental :processed-count 9
                      :last-message-id "<backfill@example.invalid>"
                      :incremental-last-message-id "<anchor@example.invalid>"
                      :incremental-pending-message-id "<pending@example.invalid>"
                      :incremental-pending-sent-at "2026-12-12T00:00:00Z"
                      :incremental-continuation-message-id "<gone@example.invalid>"
                      :incremental-continuation-sent-at "2026-12-11T00:00:00Z"
                      :incremental-continuation-envelope-id "gone"
                      :next-page "2" :page-complete? false)]
    (is (= (dissoc cursor :incremental-continuation-message-id :incremental-continuation-sent-at
                   :incremental-continuation-envelope-id :next-page :page-complete?
                   :incremental-pending-message-id :incremental-pending-sent-at)
           (backfill/restart-incremental-pass cursor)))))

(deftest capped-page-continues-after-the-readers-last-envelope-test
  (let [cursor (assoc (backfill/initial-cursor) :complete? true :phase :incremental
                      :incremental-last-message-id "<anchor@example.invalid>")
        capped (backfill/advance-incremental
                cursor
                [{:message-id "<page-one@example.invalid>" :sent-at "2026-12-12T00:00:00Z"}
                 {:message-id nil :sent-at "2026-12-11T00:00:00Z"}]
                [{:error "pagination cap reached"}]
                "2026-12-12T01:00:00Z"
                {:next-page "2" :page-complete? false :after-envelope-id "u"})]
    (is (= {:incremental-last-message-id "<anchor@example.invalid>"
            :incremental-pending-message-id "<page-one@example.invalid>"
            :incremental-continuation-envelope-id "u"
            :next-page "2" :page-complete? false}
           (select-keys capped [:incremental-last-message-id :incremental-pending-message-id
                                :incremental-continuation-envelope-id :next-page :page-complete?])))
    (is (= {:next-page "3" :page-complete? true}
           (select-keys (backfill/advance-incremental capped [] [{:error "pagination cap reached"}]
                                                      "2026-12-12T02:00:00Z"
                                                      {:next-page "3" :page-complete? true :after-envelope-id nil})
                        [:next-page :page-complete? :incremental-continuation-envelope-id])))
    (is (= {:incremental-last-message-id "<page-one@example.invalid>"}
           (select-keys (backfill/advance-incremental capped [] [] "2026-12-12T02:00:00Z")
                        [:incremental-last-message-id :incremental-continuation-envelope-id
                         :next-page :page-complete?])))))

(deftest capped-first-page-without-rfc-ids-continues-after-its-last-envelope-test
  (let [cursor (assoc (backfill/initial-cursor) :complete? true :phase :incremental)
        capped (backfill/advance-incremental
                cursor
                [{:message-id " " :sent-at "2026-12-12T00:00:00Z"}]
                [{:error "pagination cap reached"}]
                "2026-12-12T01:00:00Z"
                {:next-page nil :page-complete? false :after-envelope-id " one "})]
    (is (= (assoc cursor :incremental-updated-at "2026-12-12T01:00:00Z"
                  :incremental-continuation-envelope-id "one" :page-complete? false)
           capped))))

(deftest empty-end-restarts-a-backfill-only-once-test
  (let [resumed (assoc (backfill/initial-cursor) :processed-count 4
                       :last-message-id "<four@example.invalid>" :next-page "3" :page-complete? true)
        restarted (backfill/restart-after-empty-end resumed)]
    (is (= (assoc (backfill/initial-cursor) :restarted-after-empty-end? true) restarted))
    (is (nil? (backfill/restart-after-empty-end (assoc restarted :next-page "3" :page-complete? true))))))

(deftest backfill-restart-keeps-only-the-empty-end-marker-test
  (let [resumed (assoc (backfill/initial-cursor) :processed-count 4 :next-page "3" :page-complete? true
                       :last-message-id "<four@example.invalid>")]
    (is (= (backfill/initial-cursor) (backfill/restart-backfill resumed)))
    (is (= (assoc (backfill/initial-cursor) :restarted-after-empty-end? true)
           (backfill/restart-backfill (assoc resumed :restarted-after-empty-end? true))))))

(deftest completed-backfill-forgets-its-empty-end-restart-test
  (let [restarted (backfill/restart-after-empty-end (backfill/initial-cursor))
        chunk [{:message-id "<one@example.invalid>" :sent-at "2020-01-01T00:00:00Z"}]]
    (is (true? (:restarted-after-empty-end?
                (backfill/advance-cursor restarted chunk {:history-exhausted? false :errors []
                                                          :next-page "2" :page-complete? true
                                                          :updated-at "2026-12-15T23:00:00Z"}))))
    (is (= {:phase :incremental :complete? true :processed-count 1
            :last-message-id "<one@example.invalid>" :last-sent-at "2020-01-01T00:00:00Z"
            :updated-at "2026-12-15T23:00:00Z"}
           (backfill/advance-cursor restarted chunk {:history-exhausted? true :errors []
                                                     :updated-at "2026-12-15T23:00:00Z"})))))

(deftest skipped-envelopes-accumulate-until-read-test
  (let [cursor (backfill/initial-cursor)
        chunk {:pass :backfill :restarting? false}]
    (is (= (assoc cursor :skipped-envelope-ids ["3" "7"])
           (backfill/record-skipped-envelopes cursor {:skipped-envelope-ids ["3" "5"]} [" 7 " "3"] ["5"] chunk)))
    (is (= cursor (backfill/record-skipped-envelopes cursor {:skipped-envelope-ids ["5"]} [] ["5"] chunk)))
    (is (= (assoc cursor :skipped-envelope-ids ["5"])
           (backfill/record-skipped-envelopes cursor {:skipped-envelope-ids ["5"]} [] [] {:pass :incremental})))))

(deftest envelopes-skipped-without-an-id-keep-the-highest-count-a-pass-saw-test
  (let [cursor (backfill/initial-cursor)
        record (fn [earlier skipped options]
                 (select-keys (backfill/record-skipped-envelopes cursor earlier skipped [] options)
                              [:skipped-unidentified-count :skipped-unidentified-pass]))]
    (is (= {:skipped-unidentified-count 4 :skipped-unidentified-pass 4}
           (record {:skipped-unidentified-count 2 :skipped-unidentified-pass 2} [nil " "]
                   {:pass :backfill :restarting? false})))
    (is (= {:skipped-unidentified-count 3}
           (record {:skipped-unidentified-count 2 :skipped-unidentified-pass 2} [nil]
                   {:pass :backfill :restarting? true})))
    (is (= {:skipped-unidentified-count 3 :skipped-unidentified-pass 1}
           (record {:skipped-unidentified-count 3} [nil] {:pass :backfill :restarting? false})))
    (is (= {:skipped-unidentified-count 2 :skipped-unidentified-pass 4}
           (select-keys (backfill/record-skipped-envelopes
                         cursor {:skipped-unidentified-count 2 :skipped-unidentified-pass 4} [nil nil] []
                         {:pass :incremental})
                        [:skipped-unidentified-count :skipped-unidentified-pass])))
    (is (= {:skipped-unidentified-count 1} (record {} [nil] {:pass :incremental})))
    (is (= {} (record {} [] {:pass :backfill :restarting? false})))))

(deftest skipped-envelope-notes-count-each-mailbox-still-skipping-test
  (let [cursors {[:proton "All Mail"] {:skipped-envelope-ids ["3" "7"] :skipped-unidentified-count 1}
                 [:gmail "[Mail]/All Mail"] {:complete? true}
                 [:other "All Mail"] {:skipped-unidentified-count 2}
                 [:removed "All Mail"] {:skipped-envelope-ids ["1"]}}]
    (is (= [{:provider :proton :note "Undecodable envelopes skipped" :count 3}
            {:provider :other :note "Undecodable envelopes skipped" :count 2}]
           (backfill/skipped-envelope-notes cursors [[:gmail "[Mail]/All Mail"] [:proton "All Mail"]
                                                     [:other "All Mail"]])))
    (is (= 3 (backfill/skipped-envelope-count (get cursors [:proton "All Mail"]))))
    (is (= 0 (backfill/skipped-envelope-count {})))
    (is (= [] (backfill/skipped-envelope-notes {} [[:proton "All Mail"]])))))
