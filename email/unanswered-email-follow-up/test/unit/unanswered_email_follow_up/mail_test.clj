(ns unanswered-email-follow-up.mail-test
  (:require [clojure.test :refer [deftest is]]
            [unanswered-email-follow-up.logic.mail :as mail]))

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
  (is (= :unknown (:direction (mail/follow-up-message (assoc-in canonical [:from :email] "  ")
                                                      ["owner@example.invalid"]))))
  (is (= "<p>html</p>" (:body (mail/follow-up-message (assoc canonical :html "<p>html</p>") []))))
  (is (= "" (:body (mail/follow-up-message (assoc canonical :text nil) [])))))

(deftest header-names-may-be-keywords-or-text-test
  (is (= {"list-id" "<list.example.invalid>" "auto-submitted" "no"}
         (:headers (mail/follow-up-message (assoc canonical :headers {:List-Id "<list.example.invalid>"
                                                                      "Auto-Submitted" "no"})
                                           [])))))

(deftest public-text-is-cut-only-beyond-240-characters-test
  (let [text (fn [length] (apply str (take length (cycle "abcdefghij"))))]
    (is (= (text 240) (mail/redact-private-text (text 240))))
    (is (= (str (text 239) "…") (mail/redact-private-text (text 241))))))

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
  (is (= {:provider :proton :phase :read :gap :envelope-unreadable :envelope-id nil :page-token "4"
          :error "Envelope could not be listed"}
         (mail/coverage-error {:provider :proton :gap :envelope-unreadable :envelope-id nil :page-token "4"})))
  (is (= {:provider :proton :phase :read :gap :envelope-unreadable :envelope-id "8" :page-token nil
          :error "Envelope could not be listed"}
         (mail/coverage-error {:provider :proton :gap :envelope-unreadable :envelope-id "8" :page-token nil})))
  (is (= {:provider :proton :phase :read :gap :message-unreadable :envelope-id "8"
          :error "Mail command failed"}
         (mail/coverage-error {:provider :proton :gap :message-unreadable :envelope-id "8" :page-token "4"
                               :error "Mail command failed"})))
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

(deftest a-checkpoint-proven-gone-becomes-a-note-test
  (let [gone {:provider :proton :phase :search :gap :stop-anchor-missing
              :error "Incremental cursor not found within overlap"}
        failed-search {:provider :proton :phase :search :gap :search-failed :error "Mail command failed"}]
    (is (= {:errors [failed-search]
            :notes [{:provider :proton
                     :note "Incremental checkpoint no longer found; the pass completed on the history read"
                     :count 1}]}
           (mail/checkpoint-gone-coverage [gone failed-search])))
    (is (= {:errors [failed-search] :notes []} (mail/checkpoint-gone-coverage [failed-search])))))

(deftest a-read-that-stopped-the-pass-becomes-a-note-test
  (let [stopping {:provider :proton :phase :read :gap :message-unreadable :envelope-id "9"
                  :error "Mail command failed"}
        failed-search {:provider :proton :phase :search :gap :search-failed :error "Mail command failed"}]
    (is (= {:errors [failed-search]
            :notes [{:provider :proton :note "Read failed; the next run resumes at it" :count 1}]}
           (mail/stopped-read-coverage [stopping failed-search])))
    (is (= {:errors [failed-search] :notes []} (mail/stopped-read-coverage [failed-search])))))

(deftest undecodable-envelopes-become-notes-and-other-gaps-stay-blocking-test
  (let [skipped (fn [provider envelope-id]
                  {:provider provider :phase :read :gap :envelope-unreadable :envelope-id envelope-id
                   :error "Envelope could not be listed"})
        unreadable {:provider :proton :phase :read :gap :message-unreadable :envelope-id "9"
                    :error "Mail command failed"}
        failed-search {:provider :gmail :phase :search :gap :search-failed :error "Mail command failed"}]
    (is (= {:errors [unreadable failed-search]
            :notes [{:provider :proton :note "Undecodable envelopes skipped" :count 2}
                    {:provider :gmail :note "Undecodable envelopes skipped" :count 1}]}
           (mail/coverage-notes [(skipped :proton "1") unreadable (skipped :gmail "2")
                                 failed-search (skipped :proton "3")])))
    (is (= {:errors [] :notes []} (mail/coverage-notes [])))))

(deftest a-listed-message-is-identified-by-its-ids-else-by-a-digest-test
  (is (= [:envelope "12"] (mail/read-identity {:id "12" :messageId "<a@example.invalid>"})))
  (is (= [:envelope "12"] (mail/read-identity {:id 12})))
  (is (= [:message "<a@example.invalid>"] (mail/read-identity {:messageId "<a@example.invalid>"})))
  (is (= [:message "<a@example.invalid>"] (mail/read-identity {:message-id "<a@example.invalid>" :id " "})))
  (let [[kind digest] (mail/read-identity {:subject "Synthetic" :date "2026-12-01T00:00:00Z"})]
    (is (= :digest kind))
    (is (re-matches #"[0-9a-f]{64}" digest)))
  (is (= (mail/read-identity {:subject "Synthetic" :flags ["Seen"]})
         (mail/read-identity {:subject "Synthetic" :flags []}))
      "flags change as mail is read, so they are not part of the digest")
  (is (not= (mail/read-identity {:subject "One"}) (mail/read-identity {:subject "Two"}))))

(def ^:private stuck-read
  {:provider :proton :phase :read :gap :message-unreadable :envelope-id "f" :error "Mail command failed"})

(deftest only-a-stop-with-nothing-else-blocking-counts-as-stuck-test
  (let [stopped {:stopped-at-unreadable? true :stop-identity [:envelope "f"]
                 :errors [stuck-read {:provider :proton :phase :read :gap :envelope-unreadable :envelope-id "u"}]}]
    (is (= [:envelope "f"] (mail/counted-stop stopped)))
    (is (nil? (mail/counted-stop (update stopped :errors conj {:provider :proton :phase :search
                                                               :gap :search-failed :error "Mail command failed"})))
        "an outage elsewhere in the run never counts")
    (is (nil? (mail/counted-stop (assoc stopped :stopped-at-unreadable? false))))
    (is (nil? (mail/counted-stop (dissoc stopped :stop-identity))))))

(deftest a-continuation-starts-where-the-stopped-reading-would-resume-test
  (let [search {:query-terms ["date:7d"] :sort :newest-first :max-envelopes 10 :page-token "1"
                :after-message-id "<old@example.invalid>" :until-message-id "<last@example.invalid>"
                :stop-at-unreadable? true}]
    (is (= {:query-terms ["date:7d"] :sort :newest-first :max-envelopes 7 :page-token "2"
            :after-envelope-id "b" :until-message-id "<last@example.invalid>" :stop-at-unreadable? true}
           (mail/continuation-search search {:messages [{} {}]
                                             :resume {:page-token "2" :page-complete? false
                                                      :after-envelope-id "b" :after-message-id nil}})))
    (is (= {:query-terms ["date:7d"] :sort :newest-first :max-envelopes 1
            :until-message-id "<last@example.invalid>" :stop-at-unreadable? true}
           (mail/continuation-search (assoc search :max-envelopes 4)
                                     {:messages [{} {}] :resume {:page-token nil :page-complete? true}}))
        "the failed read spends one envelope of the shared budget")
    (is (nil? (mail/continuation-search (assoc search :max-envelopes 3)
                                        {:messages [{} {}] :resume {:page-token nil :page-complete? true}}))
        "an exhausted envelope budget is never refilled")
    (is (nil? (mail/continuation-search (assoc search :max-envelopes 1)
                                        {:messages [] :resume {:page-token nil :page-complete? true}})))
    (is (= 3 (:max-pages (mail/continuation-search (assoc search :max-pages 4)
                                                   {:messages [] :listed-pages [nil "2" "3" "4"]
                                                    :resume {:page-token "2" :page-complete? true}})))
        "the pages before the stop's page are spent; its own page is listed again")
    (is (= 1 (:max-pages (mail/continuation-search (assoc search :max-pages 2)
                                                   {:messages [] :listed-pages [nil "2"]
                                                    :resume {:page-token "2" :page-complete? true}}))))
    (is (= 2 (:max-pages (mail/continuation-search (assoc search :max-pages 2)
                                                   {:messages [] :listed-pages [nil "2"]
                                                    :resume {:page-token nil :page-complete? true}})))
        "a stop on the first listed page keeps the whole page budget")))

(deftest a-continuation-can-always-list-the-stops-own-page-test
  (is (= {:max-pages 1 :page-token "2"}
         (mail/continuation-search {:max-pages 1}
                                   {:messages [] :listed-pages [nil "2"]
                                    :resume {:page-token "2" :page-complete? true}}))
      "even when the stopped reading listed more pages than its budget"))

(deftest expired-skips-become-one-informational-note-per-mailbox-test
  (let [expired {[:proton "All Mail"] 2 [:gmail "[Mail]/All Mail"] 0 [:other "All Mail"] 1}
        notes (mail/expired-skip-notes expired [[:gmail "[Mail]/All Mail"] [:proton "All Mail"] [:other "All Mail"]])
        undecodable {:provider :proton :note "Undecodable envelopes skipped" :count 1}]
    (is (= [{:provider :proton :note "Skipped reads expired" :count 2}
            {:provider :other :note "Skipped reads expired" :count 1}]
           notes))
    (is (= [undecodable] (mail/blocking-notes (conj notes undecodable)))
        "an expiry does not keep coverage incomplete; remaining skips do")
    (is (= [] (mail/expired-skip-notes {} [[:proton "All Mail"]])))))

(deftest a-skip-without-budget-is-deferred-to-the-next-run-test
  (let [reading {:messages [{:envelope-id "a"}] :errors [stuck-read] :stopped-at-unreadable? true
                 :stop-identity [:envelope "f"] :skipped-reads [[:envelope "e"]]
                 :resume {:page-token "2" :page-complete? false :after-envelope-id "a"}}
        deferred (mail/defer-skip reading)]
    (is (= (-> reading
               (dissoc :stop-identity)
               (assoc :skipped-reads [[:envelope "e"] [:envelope "f"]] :deferred-reads [[:envelope "f"]]))
           deferred)
        "the reading keeps its stop and resume, so the next run starts at the deferred message")
    (is (nil? (mail/counted-stop deferred)) "a deferred skip is not counted as stuck again")))

(deftest skipping-past-a-stuck-read-joins-both-readings-test
  (let [undecodable (fn [id page] {:provider :proton :phase :read :gap :envelope-unreadable
                                   :envelope-id id :page-token page})
        first-reading {:messages [{:envelope-id "a"}] :errors [(undecodable "u" "2") stuck-read]
                       :resume {:page-token "2" :page-complete? false :after-envelope-id "a"}
                       :stopped-at-unreadable? true :stop-identity [:envelope "f"]
                       :read-identities [[:envelope "a"]]}
        continuation {:messages [{:envelope-id "g"}] :errors [(undecodable "u" "2") (undecodable "v" "3")]
                      :resume nil :history-exhausted? true :anchor-reached? false
                      :stopped-at-unreadable? false :read-identities [[:envelope "g"]]}]
    (is (= {:messages [{:envelope-id "a"} {:envelope-id "g"}]
            :errors [(undecodable "u" "2") (undecodable "v" "3")]
            :resume nil :history-exhausted? true :anchor-reached? false :stopped-at-unreadable? false
            :read-identities [[:envelope "a"] [:envelope "g"]]
            :skipped-reads [[:envelope "f"]]}
           (mail/skip-past first-reading continuation)))
    (is (= [[:envelope "f"] [:envelope "h"]]
           (:skipped-reads (mail/skip-past (mail/skip-past first-reading
                                                           (assoc continuation :stopped-at-unreadable? true
                                                                  :stop-identity [:envelope "h"]
                                                                  :errors [(assoc stuck-read :envelope-id "h")]))
                                           (assoc continuation :resume nil))))
        "a run can skip more than one stuck read")
    (let [id-less (fn [page] {:provider :proton :phase :read :gap :envelope-unreadable :envelope-id nil
                              :page-token page})
          joined (mail/skip-past (assoc first-reading :errors [(id-less "2") stuck-read])
                                 (assoc continuation :errors [(id-less "2") (id-less "2") (undecodable "w" "2")]))]
      (is (= [(id-less "2") (id-less "2") (undecodable "w" "2")] (:errors joined))
          "only gaps the stopped reading already reported are dropped, each once"))))
