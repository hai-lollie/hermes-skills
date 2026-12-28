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

(deftest a-chunk-stopped-mid-page-holds-the-envelope-before-the-failed-read-test
  (let [messages [{:message-id "<first@example.invalid>" :sent-at "2020-01-01T00:00:00Z"}
                  {:message-id nil :sent-at "2020-01-02T00:00:00Z"}]
        stopped (backfill/advance-cursor (backfill/initial-cursor) messages
                                         {:history-exhausted? false :errors []
                                          :next-page "4" :page-complete? false :resume-envelope-id "41"
                                          :updated-at "2026-12-15T23:00:00Z"})]
    (is (= {:processed-count 2 :last-message-id "<first@example.invalid>" :next-page "4"
            :page-complete? false :resume-envelope-id "41"}
           (select-keys stopped [:processed-count :last-message-id :next-page :page-complete?
                                 :resume-envelope-id])))
    (is (not (contains? (backfill/advance-cursor stopped [] {:history-exhausted? false :errors []
                                                             :next-page "5" :page-complete? true
                                                             :updated-at "2026-12-15T23:30:00Z"})
                        :resume-envelope-id)))
    (is (= stopped (backfill/advance-cursor stopped [] {:errors [{:error "read failed"}]
                                                        :updated-at "2026-12-15T23:30:00Z"})))
    (is (not (contains? (backfill/restart-backfill stopped) :resume-envelope-id)))))

(deftest an-old-page-token-is-dropped-when-no-page-is-left-to-resume-test
  (let [paged (assoc (backfill/initial-cursor) :next-page "2" :page-complete? true)
        position (fn [chunk]
                   (select-keys (backfill/advance-cursor paged [] (assoc chunk :updated-at "2026-12-15T23:00:00Z"))
                                [:next-page :page-complete?]))]
    (is (= {} (position {:history-exhausted? true :next-page "3" :page-complete? true}))
        "exhausted history leaves nothing to resume, even when a page is named")
    (is (= {} (position {:history-exhausted? false :next-page nil})))
    (is (= {:next-page "3" :page-complete? false}
           (position {:history-exhausted? false :next-page "3" :page-complete? false})))))

(deftest a-stuck-read-stored-without-its-run-count-counts-from-zero-test
  (let [cursor {:stuck-read {:identity [:envelope "f"]}}]
    (is (false? (backfill/skip-stuck-read? cursor [:envelope "f"] 2)))
    (is (true? (backfill/skip-stuck-read? cursor [:envelope "f"] 1)))
    (is (= {:stuck-read {:identity [:envelope "f"] :runs 1}}
           (backfill/track-stuck-reads {} cursor {:stop [:envelope "f"]})))))

(deftest a-stopped-incremental-read-advances-like-a-capped-page-test
  (let [cursor {:incremental-last-message-id "<last@example.invalid>"}
        messages [{:message-id "<new@example.invalid>" :sent-at "2026-12-15T10:00:00Z"}
                  {:message-id nil :sent-at "2026-12-15T09:00:00Z"}]]
    (is (= {:incremental-last-message-id "<last@example.invalid>"
            :incremental-updated-at "2026-12-15T23:00:00Z"
            :incremental-continuation-message-id "<new@example.invalid>"
            :incremental-continuation-sent-at "2026-12-15T10:00:00Z"
            :incremental-pending-message-id "<new@example.invalid>"
            :incremental-pending-sent-at "2026-12-15T10:00:00Z"
            :incremental-continuation-envelope-id "8"
            :next-page "3"
            :page-complete? false}
           (backfill/advance-incremental cursor messages [] "2026-12-15T23:00:00Z"
                                         {:next-page "3" :page-complete? false :after-envelope-id "8"
                                          :stopped? true})))
    (is (= cursor (backfill/advance-incremental cursor messages [{:error "Mail command failed"}]
                                                "2026-12-15T23:00:00Z"
                                                {:next-page "3" :page-complete? false
                                                 :after-envelope-id "8" :stopped? true})))))

(deftest a-page-top-retry-must-attempt-the-failed-envelope-test
  (let [page-top {:next-page "2" :page-complete? true :stopped-envelope-id "f"}]
    (is (false? (backfill/retry-missed? page-top {:attempted-ids ["f" "g"]})))
    (is (true? (backfill/retry-missed? page-top {:attempted-ids ["g" "h"]})))
    (is (true? (backfill/retry-missed? page-top {:attempted-ids [] :reached-end? true}))
        "reaching the end without the failed envelope misses it too")
    (is (false? (backfill/retry-missed? page-top {:attempted-ids []}))
        "a run that listed nothing proves nothing")
    (doseq [anchored [(assoc page-top :page-complete? false :resume-envelope-id "p")
                      (assoc page-top :page-complete? false :incremental-continuation-envelope-id "p")
                      (dissoc page-top :stopped-envelope-id)
                      (dissoc page-top :page-complete?)]]
      (is (false? (backfill/retry-missed? anchored {:attempted-ids ["g"] :reached-end? true}))
          (pr-str anchored)))))

(deftest a-page-top-retry-by-message-id-must-attempt-that-message-test
  (let [page-top {:next-page "2" :page-complete? true :stopped-message-id "<f@example.invalid>"}]
    (is (false? (backfill/retry-missed? page-top {:attempted-ids ["<f@example.invalid>"]
                                                  :attempted-message-ids ["<f@example.invalid>"]})))
    (is (true? (backfill/retry-missed? page-top {:attempted-ids ["<f@example.invalid>"]
                                                 :attempted-message-ids ["<g@example.invalid>"]}))
        "only Message-IDs prove a Message-ID marker")
    (is (true? (backfill/retry-missed? page-top {:attempted-message-ids [] :reached-end? true})))))

(deftest a-page-top-stop-without-any-id-cannot-be-retried-in-place-test
  (let [page-two {:page-token "2" :page-complete? true}]
    (is (true? (backfill/anonymous-page-top-stop? {:stopped? true} page-two)))
    (is (false? (backfill/anonymous-page-top-stop? {:stopped? true :stop-id "f"} page-two)))
    (is (false? (backfill/anonymous-page-top-stop? {:stopped? true :stop-message-id "<f@example.invalid>"}
                                                   page-two)))
    (is (false? (backfill/anonymous-page-top-stop? {:stopped? true} {:page-token "2" :page-complete? false
                                                                     :after-envelope-id "p"}))
        "a mid-page stop is anchored on the envelope read before it")
    (is (false? (backfill/anonymous-page-top-stop? {:stopped? true} {:page-token nil :page-complete? true}))
        "nothing can move ahead of the first page's top")
    (is (false? (backfill/anonymous-page-top-stop? {:stopped? false} page-two)))))

(deftest a-stop-is-remembered-until-a-run-attempts-past-it-test
  (let [cursor {:processed-count 2}]
    (is (= {:processed-count 2 :stopped-envelope-id "f"}
           (backfill/record-stop (assoc cursor :stopped-message-id "<e@example.invalid>")
                                 {:stopped-envelope-id "f" :attempted? true})))
    (is (= {:processed-count 2 :stopped-message-id "<f@example.invalid>"}
           (backfill/record-stop (assoc cursor :stopped-envelope-id "e")
                                 {:stopped-message-id "<f@example.invalid>" :attempted? true})))
    (is (= cursor (backfill/record-stop (assoc cursor :stopped-envelope-id "f" :stopped-message-id "<f>")
                                        {:attempted? true})))
    (is (= (assoc cursor :stopped-envelope-id "f")
           (backfill/record-stop (assoc cursor :stopped-envelope-id "f") {:attempted? false})))))

(deftest only-progress-counts-as-an-advance-test
  (let [cursor {:processed-count 2 :next-page "2" :page-complete? true}]
    (is (false? (backfill/advanced? cursor (assoc cursor :stopped-envelope-id "f"))))
    (is (false? (backfill/advanced? cursor (assoc cursor :stopped-message-id "<f@example.invalid>"))))
    (is (false? (backfill/advanced? cursor (assoc cursor :stuck-read {:identity [:envelope "f"] :runs 2})))
        "counting a stuck read is not progress")
    (is (false? (backfill/advanced? cursor (assoc cursor :skipped-read-ids [[:envelope "f"]])))
        "recording a skip whose continuation read nothing is not progress")
    (is (false? (backfill/advanced? cursor (assoc cursor :deferred-skips [[:envelope "f"]])))
        "deferring a skip to the next run is not progress")
    (is (false? (backfill/advanced? (assoc cursor :skipped-read-ids [[:envelope "f"]]
                                           :skipped-read-at {[:envelope "f"] "2026-11-01T00:00:00Z"})
                                    cursor))
        "an expired skip record is not progress")
    (is (false? (backfill/advanced? (assoc cursor :stopped-envelope-id "f") cursor)))
    (is (true? (backfill/advanced? cursor (assoc cursor :processed-count 3 :stopped-envelope-id "f"))))
    (is (true? (backfill/advanced? cursor (assoc cursor :next-page "3"))))))

(deftest the-incremental-window-reaches-back-to-its-checkpoint-test
  (is (= 7 (backfill/incremental-window-days 7 "2026-12-14T08:00:00Z" "2026-12-15T08:00:00Z")))
  (is (= 32 (backfill/incremental-window-days 7 "2026-11-15T08:00:00Z" "2026-12-15T08:00:00Z")))
  (is (= 7 (backfill/incremental-window-days 7 nil "2026-12-15T08:00:00Z")))
  (is (= 7 (backfill/incremental-window-days 7 "not a date" "2026-12-15T08:00:00Z"))))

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
        chunk {:pass :backfill :restarting? false}
        skips (fn [& ids] (mapv (fn [id] {:envelope-id id :page-token "2"}) ids))]
    (is (= (assoc cursor :skipped-envelope-ids ["3" "7"])
           (backfill/record-skipped-envelopes cursor {:skipped-envelope-ids ["3" "5"]} (skips " 7 " "3") ["5"] chunk)))
    (is (= cursor (backfill/record-skipped-envelopes cursor {:skipped-envelope-ids ["5"]} [] ["5"] chunk)))
    (is (= (assoc cursor :skipped-envelope-ids ["5"])
           (backfill/record-skipped-envelopes cursor {:skipped-envelope-ids ["5"]} [] [] {:pass :incremental})))))

(defn- unidentified
  "Envelopes skipped without an ID, as many as given on each listed page."
  [& page-counts]
  (vec (mapcat (fn [[page-token n]] (repeat n {:envelope-id nil :page-token page-token}))
               (partition 2 page-counts))))

(defn- unidentified-record
  "The ID-less skip record one reading leaves on a fresh cursor, from an earlier record."
  [earlier skipped options]
  (select-keys (backfill/record-skipped-envelopes (backfill/initial-cursor) earlier skipped [] options)
               [:skipped-unidentified-count :skipped-unidentified-pages]))

(deftest envelopes-skipped-without-an-id-count-once-per-page-test
  (let [chunk {:pass :backfill :restarting? false}
        first-try (unidentified-record {} (unidentified nil 1 "2" 1) chunk)]
    (is (= {:skipped-unidentified-pages {:first-page 1 "2" 1}} first-try))
    (is (= first-try (unidentified-record first-try (unidentified nil 1 "2" 1) chunk))
        "a retried chunk re-lists the same pages")
    (is (= first-try (unidentified-record first-try (unidentified "2" 1) chunk))
        "a capped resume re-lists its page")
    (is (= {:skipped-unidentified-pages {:first-page 1 "2" 2}}
           (unidentified-record first-try (unidentified "2" 2) chunk))
        "a page keeps the most it ever showed")
    (is (= {:skipped-unidentified-pages {:first-page 1 "2" 1 "3" 1}}
           (unidentified-record first-try (unidentified "3" 1) chunk))
        "distinct pages accumulate")
    (is (= 2 (backfill/skipped-envelope-count first-try)))))

(deftest a-restart-keeps-the-highest-id-less-total-and-recounts-the-new-pass-test
  (let [earlier {:skipped-unidentified-pages {:first-page 1 "2" 2}}]
    (is (= {:skipped-unidentified-count 4}
           (unidentified-record earlier (unidentified "5" 1) {:pass :backfill :restarting? true}))
        "the restarting chunk read a distinct page of the old pass")
    (is (= {:skipped-unidentified-count 3}
           (unidentified-record earlier (unidentified "2" 1) {:pass :backfill :restarting? true})))
    (is (= {:skipped-unidentified-count 3 :skipped-unidentified-pages {:first-page 1}}
           (unidentified-record {:skipped-unidentified-count 3} (unidentified nil 1)
                                {:pass :backfill :restarting? false})))
    (is (= 3 (backfill/skipped-envelope-count {:skipped-unidentified-count 3
                                               :skipped-unidentified-pages {:first-page 1}})))
    (is (= 4 (backfill/skipped-envelope-count {:skipped-unidentified-count 3
                                               :skipped-unidentified-pages {:first-page 2 "2" 2}})))))

(deftest an-incremental-run-counts-its-window-and-keeps-the-highest-run-test
  (let [backfill-pages {:skipped-unidentified-pages {"9" 1}}]
    (is (= {:skipped-unidentified-count 3 :skipped-unidentified-pages {"9" 1}}
           (unidentified-record backfill-pages (unidentified nil 2 "2" 1) {:pass :incremental})))
    (is (= {:skipped-unidentified-count 3}
           (unidentified-record {:skipped-unidentified-count 3} (unidentified nil 2 "2" 1) {:pass :incremental}))
        "the next run re-reads the same window without counting it again")
    (is (= {:skipped-unidentified-count 3}
           (unidentified-record {:skipped-unidentified-count 3} (unidentified nil 1) {:pass :incremental})))
    (is (= {} (unidentified-record {} [] {:pass :backfill :restarting? false})))))

(deftest skipped-envelope-notes-count-each-mailbox-still-skipping-test
  (let [cursors {[:proton "All Mail"] {:skipped-envelope-ids ["3" "7"] :skipped-unidentified-count 1}
                 [:gmail "[Mail]/All Mail"] {:complete? true}
                 [:other "All Mail"] {:skipped-unidentified-pages {"4" 2}}
                 [:removed "All Mail"] {:skipped-envelope-ids ["1"]}}]
    (is (= [{:provider :proton :note "Undecodable envelopes skipped" :count 3}
            {:provider :other :note "Undecodable envelopes skipped" :count 2}]
           (backfill/skipped-envelope-notes cursors [[:gmail "[Mail]/All Mail"] [:proton "All Mail"]
                                                     [:other "All Mail"]])))
    (is (= 3 (backfill/skipped-envelope-count (get cursors [:proton "All Mail"]))))
    (is (= 0 (backfill/skipped-envelope-count {})))
    (is (= [] (backfill/skipped-envelope-notes {} [[:proton "All Mail"]])))))

(deftest a-stuck-read-is-skipped-once-it-stopped-the-same-runs-in-a-row-test
  (let [twice {:stuck-read {:identity [:envelope "f"] :runs 2}}]
    (is (true? (backfill/skip-stuck-read? twice [:envelope "f"] 3)) "the third stop skips")
    (is (false? (backfill/skip-stuck-read? {:stuck-read {:identity [:envelope "f"] :runs 1}} [:envelope "f"] 3)))
    (is (false? (backfill/skip-stuck-read? twice [:envelope "g"] 3)) "another message starts over")
    (is (false? (backfill/skip-stuck-read? {} [:envelope "f"] 3)))
    (is (true? (backfill/skip-stuck-read? {} [:envelope "f"] 1)))
    (is (false? (backfill/skip-stuck-read? twice [:envelope "f"] nil)) "nil disables the rule")
    (is (true? (backfill/skip-stuck-read? {:skipped-read-ids [[:envelope "f"]]} [:envelope "f"] 3))
        "a message skipped before is skipped again at once")
    (is (false? (backfill/skip-stuck-read? {:skipped-read-ids [[:envelope "f"]]} [:envelope "f"] nil)))
    (is (false? (backfill/skip-stuck-read? twice nil 3)))))

(deftest stuck-reads-are-counted-until-read-replaced-or-skipped-test
  (let [earlier {:stuck-read {:identity [:envelope "f"] :runs 1} :skipped-read-ids [[:digest "d"]]}
        cursor {:processed-count 0}]
    (is (= {:processed-count 0 :stuck-read {:identity [:envelope "f"] :runs 2} :skipped-read-ids [[:digest "d"]]}
           (backfill/track-stuck-reads cursor earlier {:stop [:envelope "f"]})))
    (is (= {:processed-count 0 :stuck-read {:identity [:envelope "g"] :runs 1} :skipped-read-ids [[:digest "d"]]}
           (backfill/track-stuck-reads cursor earlier {:stop [:envelope "g"]})))
    (is (= {:processed-count 0 :skipped-read-ids [[:digest "d"] [:envelope "f"]]}
           (backfill/track-stuck-reads cursor earlier {:skipped [[:envelope "f"]]})))
    (is (= {:processed-count 0 :stuck-read {:identity [:envelope "f"] :runs 1}
            :skipped-read-ids [[:digest "d"] [:envelope "b"]]}
           (backfill/track-stuck-reads cursor earlier {:skipped [[:envelope "b"]] :read-identities [[:envelope "c"]]}))
        "skipping another message keeps the count of one the run never reached")
    (is (= {:processed-count 0 :skipped-read-ids [[:digest "d"]]}
           (backfill/track-stuck-reads cursor earlier {:read-identities [[:envelope "f"]]}))
        "reading the message resets its count")
    (is (= {:processed-count 0 :stuck-read {:identity [:envelope "f"] :runs 1}}
           (backfill/track-stuck-reads cursor earlier {:read-identities [[:digest "d"] [:envelope "a"]]}))
        "a skipped message read later leaves the record; a run that never met the stuck one keeps its count")
    (is (= cursor (backfill/track-stuck-reads (assoc cursor :stuck-read {:identity [:envelope "x"] :runs 9}
                                                     :skipped-read-ids [[:envelope "x"]])
                                              {} {}))
        "the record comes from the earlier cursor, so a page-one restart keeps it")
    (is (= (assoc cursor :stuck-read {:identity [:envelope "f"] :runs 1} :skipped-read-ids [[:digest "d"]])
           (backfill/track-stuck-reads (assoc cursor :stuck-read {:identity [:envelope "x"] :runs 9}) earlier {})))))

(deftest deferred-skips-are-hidden-until-a-run-reads-on-test
  (let [earlier {:deferred-skips [[:envelope "f"]] :skipped-read-ids [[:envelope "f"]]}
        cursor {:processed-count 0}]
    (is (= [[:envelope "f"] [:envelope "g"]]
           (:deferred-skips (backfill/track-stuck-reads cursor earlier {:skipped [[:envelope "f"] [:envelope "g"]]
                                                                         :deferred [[:envelope "g"]]})))
        "a run that read nothing keeps the earlier deferrals and adds its own")
    (is (= [[:envelope "h"]]
           (:deferred-skips (backfill/track-stuck-reads cursor earlier {:read-identities [[:envelope "x"]]
                                                                         :deferred [[:envelope "h"]]})))
        "a run that read on has moved past the earlier deferrals")
    (is (nil? (:deferred-skips (backfill/track-stuck-reads cursor earlier {:read-identities [[:envelope "x"]]}))))
    (is (nil? (:deferred-skips (backfill/track-stuck-reads (assoc cursor :deferred-skips [[:envelope "q"]])
                                                           {} {})))
        "the record comes from the earlier cursor")))

(deftest skips-remember-when-they-were-first-made-test
  (let [earlier {:skipped-read-ids [[:envelope "a"] [:envelope "b"]]
                 :skipped-read-at {[:envelope "a"] "2026-12-01T00:00:00Z" [:envelope "b"] "2026-12-02T00:00:00Z"}}]
    (is (= {:skipped-read-ids [[:envelope "a"] [:envelope "c"]]
            :skipped-read-at {[:envelope "a"] "2026-12-01T00:00:00Z" [:envelope "c"] "2026-12-20T00:00:00Z"}}
           (backfill/track-stuck-reads {} earlier {:skipped [[:envelope "a"] [:envelope "c"]]
                                                   :read-identities [[:envelope "b"]]
                                                   :at "2026-12-20T00:00:00Z"}))
        "a re-skip keeps its first time; a read drops its record and time")
    (is (= {} (backfill/track-stuck-reads {} (assoc earlier :skipped-read-ids []) {:at "2026-12-20T00:00:00Z"}))
        "times are kept only for recorded skips")))

(deftest skipped-reads-expire-after-the-configured-days-test
  (let [now "2026-12-31T00:00:00Z"
        cursor {:processed-count 4
                :skipped-read-ids [[:digest "legacy"] [:envelope "edge"] [:envelope "new"] [:envelope "old"]]
                :skipped-read-at {[:envelope "old"] "2026-11-30T23:59:59Z"
                                  [:envelope "edge"] "2026-12-01T00:00:00Z"
                                  [:envelope "new"] "2026-12-30T00:00:00Z"}
                :deferred-skips [[:envelope "old"] [:envelope "new"]]}]
    (is (= {:expired 1
            :cursor {:processed-count 4
                     :skipped-read-ids [[:digest "legacy"] [:envelope "edge"] [:envelope "new"]]
                     :skipped-read-at {[:digest "legacy"] now
                                       [:envelope "edge"] "2026-12-01T00:00:00Z"
                                       [:envelope "new"] "2026-12-30T00:00:00Z"}
                     :deferred-skips [[:envelope "new"]]}}
           (backfill/expire-skipped-reads cursor now 30))
        "older than 30 days expires; exactly 30 days stays; a record without a time is timed now")
    (is (= {:expired 0
            :cursor (assoc cursor :skipped-read-at (assoc (:skipped-read-at cursor) [:digest "legacy"] now))}
           (backfill/expire-skipped-reads cursor now nil))
        "nil never expires but still times untimed records")
    (is (= {:expired 0 :cursor {:skipped-read-ids [[:envelope "x"]] :skipped-read-at {[:envelope "x"] now}}}
           (backfill/expire-skipped-reads {:skipped-read-ids [[:envelope "x"]]
                                           :skipped-read-at {[:envelope "x"] "not a time"}}
                                          now 30))
        "an unreadable time is replaced, never treated as expired")
    (is (= {:expired 2 :cursor {:processed-count 1}}
           (backfill/expire-skipped-reads {:processed-count 1
                                           :skipped-read-ids [[:envelope "x"] [:envelope "y"]]
                                           :skipped-read-at {[:envelope "x"] "2026-01-01T00:00:00Z"
                                                             [:envelope "y"] "2026-01-02T00:00:00Z"}
                                           :deferred-skips [[:envelope "y"]]}
                                          now 30)))
    (is (= {:expired 0 :cursor {:processed-count 1}} (backfill/expire-skipped-reads {:processed-count 1} now 30)))))

(deftest a-huge-expiry-never-overflows-and-expires-nothing-test
  (let [cursor {:skipped-read-ids [[:envelope "x"]] :skipped-read-at {[:envelope "x"] "2000-01-01T00:00:00Z"}}]
    (is (= {:expired 0 :cursor cursor} (backfill/expire-skipped-reads cursor "2026-12-31T00:00:00Z" Long/MAX_VALUE)))
    (is (= 1 (:expired (backfill/expire-skipped-reads cursor "2026-12-31T00:00:00Z" 1))))
    (is (= 0 (:expired (backfill/expire-skipped-reads {:skipped-read-ids [[:envelope "x"]]
                                                       :skipped-read-at {[:envelope "x"] "2027-01-31T00:00:00Z"}}
                                                      "2026-12-31T00:00:00Z" 1)))
        "a skip time after the run's clock is never expired")))

(deftest expiring-a-skip-forgets-its-stuck-count-test
  (let [old "2026-11-01T00:00:00Z"
        cursor {:skipped-read-ids [[:digest "d"]] :skipped-read-at {[:digest "d"] old}
                :stuck-read {:identity [:digest "d"] :runs 2}}]
    (is (= {:expired 1 :cursor {}} (backfill/expire-skipped-reads cursor "2026-12-31T00:00:00Z" 30))
        "the expired message starts its three-run count afresh")
    (is (= {:identity [:envelope "other"] :runs 2}
           (:stuck-read (:cursor (backfill/expire-skipped-reads (assoc cursor :stuck-read {:identity [:envelope "other"]
                                                                                           :runs 2})
                                                                "2026-12-31T00:00:00Z" 30))))
        "a count for another message stays")
    (is (= {:identity [:digest "d"] :runs 2}
           (:stuck-read (:cursor (backfill/expire-skipped-reads cursor "2026-11-02T00:00:00Z" 30))))
        "a skip that has not expired keeps its count")))

(deftest skipped-reads-are-counted-beside-undecodable-envelopes-test
  (let [cursors {[:proton "All Mail"] {:skipped-envelope-ids ["3"] :skipped-read-ids [[:envelope "f"] [:digest "d"]]}
                 [:gmail "[Mail]/All Mail"] {:skipped-read-ids [[:message "<m@example.invalid>"]]}}]
    (is (= 2 (backfill/skipped-read-count (get cursors [:proton "All Mail"]))))
    (is (= 0 (backfill/skipped-read-count {})))
    (is (= [{:provider :gmail :note "Unreadable messages skipped" :count 1}
            {:provider :proton :note "Undecodable envelopes skipped" :count 1}
            {:provider :proton :note "Unreadable messages skipped" :count 2}]
           (backfill/skipped-envelope-notes cursors [[:gmail "[Mail]/All Mail"] [:proton "All Mail"]])))))
