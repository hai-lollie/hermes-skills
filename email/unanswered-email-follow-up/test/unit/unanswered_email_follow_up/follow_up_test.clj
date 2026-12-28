(ns unanswered-email-follow-up.follow-up-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [unanswered-email-follow-up.logic.follow-up :as follow-up]))

(def ^:private locales
  [{:locale "en-US"
    :question-patterns ["(?i)\\?"]
    :direct-request-patterns ["(?i)\\b(?:could|would|can you|please|let me know)\\b"]
    :automated-sender-patterns ["(?i)(?:no-?reply|donotreply|bot)"]
    :automated-content-patterns ["(?i)\\b(?:unsubscribe|automatic notification)\\b"]
    :transactional-subject-patterns ["(?i)\\b(?:payment|receipt|invoice|order|shipping|subscription)\\b"]
    :reply-suggestion "Thanks for your message. I’ll review this and reply soon."}])

(defn- message
  [message-id thread-id direction sent-at body]
  {:message-id message-id
   :thread-id thread-id
   :direction direction
   :sent-at sent-at
   :subject "Report question"
   :from {:name "Friend" :email "friend@example.com"}
   :to [{:name "Owner" :email "owner@example.com"}]
   :body body})

(deftest incoming-question-older-than-seven-days-without-reply-is-a-candidate-test
  (let [messages [(message "incoming" "thread-1" :incoming "2026-12-01T12:00:00Z"
                           "Could you send the report?")
                  (message "recent" "thread-2" :incoming "2026-12-13T12:00:00Z"
                           "Could you send the report?")]]
    (is (match? [{:subject "Report question"
                  :language "en-US"
                  :summary "Could you send the report?"
                  :reply-suggestion string?}]
                (follow-up/candidates locales messages "2026-12-14T12:00:00Z")))))

(deftest candidates-are-listed-by-their-latest-message-oldest-first-test
  (let [days (range 1 13)
        messages (map #(message (str "incoming-" %) (str "thread-" %) :incoming
                                (format "2026-12-%02dT12:00:00Z" %) "Could you send the report?")
                      (reverse days))]
    (is (= (map #(format "2026-12-%02dT12:00:00Z" %) days)
           (map :latest-sent-at (follow-up/candidates locales messages "2026-12-27T12:00:00Z"))))))

(deftest an-address-that-is-not-text-does-not-stop-the-scan-test
  (let [odd (assoc (message "odd" nil :incoming "2026-12-01T12:00:00Z" "Could you send the report?")
                   :subject "Odd recipient" :to [{:email 7} {:email nil} {:email "owner@example.com"}])
        good (message "good" "thread-good" :incoming "2026-12-02T12:00:00Z" "Could you send the report?")]
    (is (= ["Odd recipient" "Report question"]
           (map :subject (follow-up/candidates locales [odd good] "2026-12-14T12:00:00Z"))))))

(deftest a-later-outgoing-reply-clears-the-thread-test
  (let [messages [(message "incoming" "thread-1" :incoming "2026-12-01T12:00:00Z"
                           "Could you send the report?")
                  (message "outgoing" "thread-1" :outgoing "2026-12-10T12:00:00Z"
                           "Here is the report.")]]
    (is (empty? (follow-up/candidates locales messages "2026-12-14T12:00:00Z")))))

(deftest a-reply-of-unknown-or-equal-time-clears-the-thread-in-any-order-test
  (let [request (message "<request@example.invalid>" "thread-1" :incoming "2026-12-01T12:00:00Z"
                         "Could you send the report?")]
    (doseq [reply-time [nil "" "last Tuesday" "2026-12-01T12:00:00Z" "2026-12-01T13:00:00+01:00"]
            :let [reply (message "<reply@example.invalid>" "thread-1" :outgoing reply-time "Here it is.")]
            messages [[request reply] [reply request]]]
      (is (= [] (follow-up/candidates locales messages "2026-12-14T12:00:00Z")) (pr-str reply-time)))))

(deftest a-request-that-answers-an-undated-reply-still-needs-an-answer-test
  (doseq [reply-time [nil "2026-12-02T12:00:00Z"]
          header [{:references ["<first@example.invalid>" "<reply@example.invalid>"]}
                  {:in-reply-to "<reply@example.invalid>"}]
          :let [reply (message "<reply@example.invalid>" "thread-1" :outgoing reply-time "Which one?")
                follow-up-request (merge (message "<second@example.invalid>" "thread-1" :incoming
                                                  "2026-12-02T12:00:00Z" "The yearly one.")
                                         header)]
          messages [[reply follow-up-request] [follow-up-request reply]]]
    (is (= ["The yearly one."]
           (map :summary (follow-up/candidates locales messages "2026-12-14T12:00:00Z")))
        (pr-str reply-time header))))

(deftest an-undated-incoming-message-never-counts-as-an-answer-test
  (let [messages [(message "<request@example.invalid>" "thread-1" :incoming "2026-12-01T12:00:00Z"
                           "Could you send the report?")
                  (message "<nudge@example.invalid>" "thread-1" :incoming nil "Any news?")]]
    (is (= ["Could you send the report?"]
           (map :summary (follow-up/candidates locales messages "2026-12-14T12:00:00Z"))))))

(deftest an-undated-reply-without-a-message-id-still-clears-the-thread-test
  (doseq [missing-id [nil "" "  "]]
    (let [messages [(assoc (message "<request@example.invalid>" "thread-1" :incoming "2026-12-01T12:00:00Z"
                                    "Could you send the report?")
                           :references ["<first@example.invalid>"])
                    (message missing-id "thread-1" :outgoing nil "Here it is.")]]
      (is (= [] (follow-up/candidates locales messages "2026-12-14T12:00:00Z")) (pr-str missing-id)))))

(deftest an-undated-copy-of-a-reply-sent-before-the-request-does-not-answer-it-test
  (let [sent (message "<reply@example.invalid>" "thread-1" :outgoing "2026-12-01T12:00:00Z" "Here it is.")
        undated-copy (assoc sent :mailbox "Inbox" :sent-at nil :thread-id "thread-1")
        request (message "<request@example.invalid>" "thread-1" :incoming "2026-12-03T12:00:00Z"
                         "Could you send the other report?")]
    (doseq [messages [[sent undated-copy request] [request undated-copy sent]]]
      (is (= ["Could you send the other report?"]
             (map :summary (follow-up/candidates locales messages "2026-12-14T12:00:00Z")))))))

(deftest an-undated-reply-that-earlier-mail-already-answers-is-older-than-the-request-test
  (let [undated (message "<undated@example.invalid>" "thread-1" :outgoing nil "Which one?")
        answering (fn [id direction sent-at earlier-id]
                    (assoc (message (str "<" id "@example.invalid>") "thread-1" direction sent-at "Could you check?")
                           :in-reply-to (str "<" earlier-id "@example.invalid>")))
        chain (map (fn [n]
                     (answering (str "n" n) :incoming nil (if (zero? n) "undated" (str "n" (dec n)))))
                   (range 50))
        waiting (fn [messages] (count (follow-up/candidates locales messages "2026-12-14T12:00:00Z")))]
    (is (= 1 (waiting (concat [undated] chain [(answering "last" :incoming "2026-12-03T12:00:00Z" "n49")])))
        "the request answers it through other undated mail")
    (is (= 1 (waiting [undated
                       (answering "own" :outgoing "2026-12-02T12:00:00Z" "undated")
                       (message "<last@example.invalid>" "thread-1" :incoming "2026-12-03T12:00:00Z"
                                "Could you check?")]))
        "other mail from before the request answers it")
    (is (= 1 (waiting [undated
                       (assoc (answering "unnamed" :incoming "2026-12-02T12:00:00Z" "undated") :message-id nil)
                       (message "<last@example.invalid>" "thread-1" :incoming "2026-12-03T12:00:00Z"
                                "Could you check?")]))
        "also when that mail has no Message-ID")
    (is (= 0 (waiting [undated
                       (message "<last@example.invalid>" "thread-1" :incoming "2026-12-03T12:00:00Z"
                                "Could you check?")
                       (answering "unknown" :incoming nil "undated")]))
        "undated mail that answers it proves nothing")
    (is (= 0 (waiting [(assoc undated :in-reply-to "<last@example.invalid>")
                       (answering "last" :incoming "2026-12-03T12:00:00Z" "last")]))
        "a message that names itself is no loop")
    (is (= 0 (waiting [(message "<last@example.invalid>" "thread-1" :incoming "2026-12-03T12:00:00Z" "Could you check?")
                       (assoc (answering "same-time" :outgoing "2026-12-03T12:00:00Z" "last")
                              :references ["<last@example.invalid>" "<same-time@example.invalid>"])]))
        "a reply that names itself is not older than the request")
    (is (= 0 (waiting [(message "<last@example.invalid>" "thread-1" :incoming "2026-12-03T12:00:00Z" "Could you check?")
                       (answering "same-time" :outgoing "2026-12-03T12:00:00Z" "other")
                       (answering "same-time" :outgoing "2026-12-03T12:00:00Z" "other")
                       (answering "other" :incoming nil "same-time")]))
        "nor one that names itself through other mail or its own copy")
    (is (= 0 (waiting [(message "<last@example.invalid>" "thread-1" :incoming "2026-12-03T12:00:00Z" "Could you check?")
                       (assoc (answering "same-time" :outgoing "2026-12-03T12:00:00Z" "same-time")
                              :message-id "<same-time@example.invalid> <other@example.invalid>")
                       (assoc (answering "same-time" :outgoing "2026-12-03T12:00:00Z" "same-time")
                              :message-id "<same-time@example.invalid> <alias@example.invalid>")]))
        "nor through a copy that shares only one ID")))

(deftest every-id-of-an-odd-message-id-header-counts-test
  (let [odd-reply (fn [id sent-at] (message (str "<alias@example.invalid> <" id "@example.invalid>") "thread-1"
                                            :outgoing sent-at "Here it is."))
        request (message "<request@example.invalid>" "thread-1" :incoming "2026-12-03T12:00:00Z" "Could you check?")
        waiting (fn [messages] (count (follow-up/candidates locales messages "2026-12-14T12:00:00Z")))]
    (is (= 1 (waiting [(odd-reply "reply" nil) (assoc request :in-reply-to "<reply@example.invalid>")]))
        "the request answers it by its second ID")
    (is (= 1 (waiting [(message "<first@example.invalid>" "thread-1" :outgoing nil "Which one?")
                       (assoc (odd-reply "between" nil) :direction :incoming :in-reply-to "<first@example.invalid>")
                       (assoc request :in-reply-to "<between@example.invalid>")]))
        "through mail named by its second ID")
    (is (= 1 (waiting [(odd-reply "reply" nil)
                       (assoc (odd-reply "earlier" "2026-12-02T12:00:00Z")
                              :direction :incoming :in-reply-to "<reply@example.invalid>")
                       request]))
        "earlier mail that shares only one ID is still evidence")
    (is (= 0 (waiting [(odd-reply "old" "2026-12-01T12:00:00Z") request (odd-reply "new" nil)]))
        "one shared ID does not make two messages copies")))

(deftest read-evidence-names-each-read-message-and-candidates-carry-their-latest-test
  (let [question (assoc (message "<question@example.invalid>" "thread-1" :incoming "2026-12-01T12:00:00Z"
                                 "Could you send the report?")
                        :provider "proton" :mailbox "All Mail" :envelope-id "7")
        no-rfc (assoc (message " " "thread-2" :incoming "2026-12-02T12:00:00Z" "Could you call me?")
                      :provider "proton" :mailbox "All Mail" :envelope-id "8")
        no-rfc-evidence [:envelope "proton" "All Mail" "8" "2026-12-02T12:00:00Z"
                         [:native "proton" "All Mail" "thread-2"]]]
    (is (= #{[:rfc "<question@example.invalid>"] no-rfc-evidence}
           (follow-up/read-evidence [question no-rfc])))
    (is (= #{} (follow-up/read-evidence [])))
    (is (= #{[:rfc "<question@example.invalid>"] no-rfc-evidence}
           (set (map :latest-evidence (follow-up/candidates locales [question no-rfc]
                                                            "2026-12-14T12:00:00Z")))))
    (is (= #{"2026-12-01T12:00:00Z" "2026-12-02T12:00:00Z"}
           (set (map :latest-sent-at (follow-up/candidates locales [question no-rfc]
                                                           "2026-12-14T12:00:00Z")))))))

(deftest a-message-without-usable-ids-gives-no-evidence-test
  (let [base (assoc (message nil "thread-3" :incoming "2026-12-03T12:00:00Z" "Could you call me?")
                    :provider "proton" :mailbox "All Mail")
        without-ids [base (assoc base :envelope-id " ") (assoc base :envelope-id "9" :sent-at nil)]]
    (is (= #{} (follow-up/read-evidence without-ids)))
    (is (= [nil] (mapv :latest-evidence (follow-up/candidates locales [base] "2026-12-14T12:00:00Z"))))))

(deftest a-renumbered-envelope-does-not-match-another-message-test
  (let [candidate-latest (assoc (message nil "thread-4" :incoming "2026-12-04T12:00:00Z" "Could you call me?")
                                :provider "proton" :mailbox "All Mail" :envelope-id "10")
        renumbered (assoc (message nil "thread-5" :outgoing "2026-12-09T12:00:00Z" "Unrelated.")
                          :provider "proton" :mailbox "All Mail" :envelope-id "10")
        evidence (:latest-evidence (first (follow-up/candidates locales [candidate-latest]
                                                                "2026-12-14T12:00:00Z")))]
    (is (not (contains? (follow-up/read-evidence [renumbered]) evidence)))
    (is (not (contains? (follow-up/read-evidence [(assoc renumbered :thread-id "thread-4")]) evidence)))
    (is (contains? (follow-up/read-evidence [candidate-latest]) evidence))))

(deftest incoming-response-to-an-earlier-outgoing-message-counts-test
  (let [messages [(message "outgoing" "thread-1" :outgoing "2026-12-01T12:00:00Z"
                           "Could you review this?")
                  (message "incoming" "thread-1" :incoming "2026-12-02T12:00:00Z"
                           "I see your point, thank you.")]]
    (is (match? [{:thread-id "thread-1" :summary "I see your point, thank you."}]
                (follow-up/candidates locales messages "2026-12-14T12:00:00Z")))))

(deftest newsletters-and-autonomous-mail-are-excluded-test
  (let [newsletter (assoc (message "newsletter" "thread-1" :incoming "2026-12-01T12:00:00Z"
                                   "Could you review our offer?")
                          :headers {"list-unsubscribe" "<https://example.com/leave>"})
        robot (assoc-in (message "robot" "thread-2" :incoming "2026-12-01T12:00:00Z"
                                 "Could you review this?")
                        [:from :email] "no-reply@example.com")]
    (is (empty? (follow-up/candidates locales [newsletter robot] "2026-12-14T12:00:00Z")))))

(deftest null-and-blank-list-unsubscribe-values-remain-eligible-test
  (let [null-header (assoc-in (message "null-header" "thread-null" :incoming "2026-12-01T12:00:00Z"
                                       "Could you send the report?")
                              [:headers "list-unsubscribe"] nil)
        blank-header (assoc-in (message "blank-header" "thread-blank" :incoming "2026-12-02T12:00:00Z"
                                        "Could you send the document?")
                               [:headers "list-unsubscribe"] "")]
    (is (match? #{"null-header" "blank-header"}
                (into #{}
                      (map #(get-in % [:latest-message :message-id]))
                      (follow-up/candidates locales [null-header blank-header]
                                            "2026-12-14T12:00:00Z"))))))

(deftest no-request-future-and-malformed-messages-are-skipped-test
  (let [no-request (message "ordinary" "thread-1" :incoming "2026-12-01T12:00:00Z"
                            "Here is the document you mentioned.")
        future (message "future" "thread-2" :incoming "2026-12-20T12:00:00Z"
                        "Could you review this?")
        malformed (assoc (message "broken" "thread-3" :incoming "2026-12-01T12:00:00Z"
                                  "Could you review this?")
                         :sent-at nil)]
    (is (empty? (follow-up/candidates locales [no-request future malformed]
                                      "2026-12-14T12:00:00Z")))))

(deftest rfc-references-join-an-outgoing-question-to-its-response-test
  (let [outgoing (assoc (message "root" nil :outgoing "2026-12-01T12:00:00Z"
                                 "Could you review this?")
                        :thread-id nil)
        incoming (assoc (message "reply" nil :incoming "2026-12-02T12:00:00Z"
                                 "I see your point, thank you.")
                        :thread-id nil :references ["root"])]
    (is (match? [{:thread-id "root" :summary "I see your point, thank you."}]
                (follow-up/candidates locales [outgoing incoming] "2026-12-14T12:00:00Z")))))

(deftest rfc-references-join-transitive-later-outgoing-replies-test
  (let [root (assoc (message "root" nil :outgoing "2026-12-01T12:00:00Z"
                             "Could you review this?")
                    :thread-id nil)
        incoming (assoc (message "reply" nil :incoming "2026-12-02T12:00:00Z"
                                 "I see your point, thank you.")
                        :thread-id nil :references ["root"])
        later-outgoing (assoc (message "answer" nil :outgoing "2026-12-03T12:00:00Z"
                                       "Here is the report.")
                              :thread-id nil :in-reply-to ["reply"])]
    (is (empty? (follow-up/candidates locales [root incoming later-outgoing]
                                      "2026-12-14T12:00:00Z")))))

(deftest native-thread-ids-are-scoped-by-provider-and-mailbox-test
  (let [gmail-incoming (assoc (message "gmail-incoming" "shared" :incoming "2026-12-01T12:00:00Z"
                                       "Could you send the report?")
                              :provider :gmail :mailbox "All Mail")
        gmail-outgoing (assoc (message "gmail-outgoing" "shared" :outgoing "2026-12-10T12:00:00Z"
                                       "Here is the report.")
                              :provider :gmail :mailbox "All Mail")
        proton-incoming (assoc (message "proton-incoming" "shared" :incoming "2026-12-01T12:00:00Z"
                                        "Could you send the report?")
                               :provider :proton :mailbox "All Mail")
        results (follow-up/candidates locales [gmail-incoming gmail-outgoing proton-incoming]
                                      "2026-12-14T12:00:00Z")]
    (is (= 1 (count results)))
    (is (= :proton (get-in results [0 :latest-message :provider])))))

(deftest standalone-messages-use-fallback-despite-distinct-message-ids-test
  (let [incoming (message "incoming-id" nil :incoming "2026-12-01T12:00:00Z"
                          "Could you send the report?")
        outgoing (message "outgoing-id" nil :outgoing "2026-12-10T12:00:00Z"
                          "Here is the report.")]
    (is (empty? (follow-up/candidates locales [incoming outgoing]
                                      "2026-12-14T12:00:00Z")))))

(deftest missing-message-ids-never-union-unrelated-native-threads-test
  (let [first-incoming (message nil "thread-a" :incoming "2026-12-01T12:00:00Z"
                                "Could you send the report?")
        second-incoming (message nil "thread-b" :incoming "2026-12-02T12:00:00Z"
                                 "Could you send the report?")]
    (is (= 2 (count (follow-up/candidates locales [first-incoming second-incoming]
                                          "2026-12-14T12:00:00Z"))))))

(deftest auto-submitted-no-remains-eligible-but-automated-values-do-not-test
  (let [base (message "incoming" "thread-1" :incoming "2026-12-01T12:00:00Z"
                      "Could you send the report?")]
    (is (= 1 (count (follow-up/candidates locales
                                          [(assoc-in base [:headers "auto-submitted"] "no")]
                                          "2026-12-14T12:00:00Z"))))
    (is (empty? (follow-up/candidates locales
                                      [(assoc-in base [:headers "auto-submitted"] "auto-generated")]
                                      "2026-12-14T12:00:00Z")))))

(deftest outgoing-automated-looking-reply-still-clears-the-thread-test
  (let [incoming (message "incoming" "thread-1" :incoming "2026-12-01T12:00:00Z"
                          "Could you send the report?")
        outgoing (message "outgoing" "thread-1" :outgoing "2026-12-10T12:00:00Z"
                          "Here is the report. Do not reply")
        automation-locales (assoc-in locales [0 :automated-content-patterns] ["(?i)do not reply"])]
    (is (empty? (follow-up/candidates automation-locales [incoming outgoing]
                                      "2026-12-14T12:00:00Z")))))

(deftest automated-incoming-notice-does-not-hide-a-human-question-test
  (let [human (message "human" "thread-1" :incoming "2026-12-01T12:00:00Z"
                       "Could you send the report?")
        automated (assoc (message "auto" "thread-1" :incoming "2026-12-02T12:00:00Z"
                                  "Automatic acknowledgement")
                         :headers {"auto-submitted" "auto-replied"})]
    (is (match? [{:summary "Could you send the report?" :latest-message {:message-id "human"}}]
                (follow-up/candidates locales [human automated]
                                      "2026-12-14T12:00:00Z")))))

(deftest scalar-multi-id-reply-header-joins-the-existing-thread-test
  (let [root (message "root" nil :outgoing "2026-12-01T12:00:00Z"
                      "Could you review this?")
        incoming (assoc (message "reply" nil :incoming "2026-12-02T12:00:00Z"
                                 "I see your point, thank you.")
                        :references ["root"])
        outgoing (assoc (message "answer" nil :outgoing "2026-12-03T12:00:00Z"
                                 "Here is the report.")
                        :in-reply-to "reply root")]
    (is (empty? (follow-up/candidates locales [root incoming outgoing]
                                      "2026-12-14T12:00:00Z")))))

(deftest address-redaction-precedes-summary-sentence-splitting-test
  (let [incoming (message "incoming" "thread-1" :incoming "2026-12-01T12:00:00Z"
                          "Could you reply to owner@example.com?")]
    (is (match? [{:summary "Could you reply to [redacted-email]?"}]
                (follow-up/candidates locales [incoming] "2026-12-14T12:00:00Z")))))

(deftest subject-and-participants-fallback-joins-only-the-same-conversation-test
  (let [outgoing (assoc (message nil nil :outgoing "2026-12-01T12:00:00Z"
                                 "Could you review this?")
                        :message-id nil :thread-id nil)
        incoming (assoc (message nil nil :incoming "2026-12-02T12:00:00Z"
                                 "I see your point, thank you.")
                        :message-id nil :thread-id nil)
        unrelated (assoc-in (message "other" nil :incoming "2026-12-03T12:00:00Z"
                                     "I see your point, thank you.")
                            [:to 0 :email] "other@example.com")]
    (is (match? [{:thread-id [:subject "report question" ["friend@example.com" "owner@example.com"]]
                  :summary "I see your point, thank you."}]
                (follow-up/candidates locales [outgoing incoming unrelated]
                                      "2026-12-14T12:00:00Z")))))

(deftest summary-prefers-the-direct-request-and-bounds-reply-context-test
  (let [long-context (apply str (repeat 250 "Background detail. "))
        incoming (message "incoming" "thread-1" :incoming "2026-12-01T12:00:00Z"
                          (str long-context "\n> Earlier quoted text\nCould you send the report?"))
        candidate (first (follow-up/candidates locales [incoming] "2026-12-14T12:00:00Z"))]
    (is (= "Could you send the report?" (:summary candidate)))
    (is (string? (:reply-context candidate)))
    (is (<= (count (:reply-context candidate)) 2000))))

(deftest reply-context-excludes-long-quoted-content-before-bounding-test
  (let [request "Could you send the current report?"
        quoted-newsletter (apply str (repeat 180 "Quoted newsletter detail. "))
        incoming (message "incoming" "thread-1" :incoming "2026-12-01T12:00:00Z"
                          (str "<p>" request "</p><blockquote>" quoted-newsletter "</blockquote>"))
        candidate (first (follow-up/candidates locales [incoming] "2026-12-14T12:00:00Z"))]
    (is (= request (:reply-context candidate)))))

(deftest url-query-strings-are-not-direct-questions-test
  (let [incoming (message "incoming" "thread-1" :incoming "2026-12-01T12:00:00Z"
                          "<p>Track <a href=\"https://example.invalid/track?code=1\">https://example.invalid/track?code=1</a></p>")]
    (is (empty? (follow-up/candidates locales [incoming] "2026-12-14T12:00:00Z")))))

(deftest summary-url-query-fragments-do-not-outrank-the-explicit-request-test
  (let [incoming (message "incoming" "thread-1" :incoming "2026-12-01T12:00:00Z"
                          "See https://example.invalid/help?please=ignore. Could you review the report?")]
    (is (match? [{:summary "Could you review the report?"}]
                (follow-up/candidates locales [incoming] "2026-12-14T12:00:00Z")))))

(deftest html-quoted-request-alone-does-not-create-a-candidate-test
  (let [incoming (message "incoming" "thread-1" :incoming "2026-12-01T12:00:00Z"
                          "<p>Here is your document.</p><blockquote><p>Could you send the report?</p></blockquote>")]
    (is (empty? (follow-up/candidates locales [incoming] "2026-12-14T12:00:00Z")))))

(deftest summary-prefers-an-explicit-request-over-a-greeting-question-test
  (let [incoming (message "incoming" "thread-1" :incoming "2026-12-01T12:00:00Z"
                          "How are you? Could you review this?")]
    (is (match? [{:summary "Could you review this?"}]
                (follow-up/candidates locales [incoming] "2026-12-14T12:00:00Z")))))

(deftest generic-question-selection-also-excludes-greeting-only-lines-test
  (let [incoming (message "incoming" "thread-1" :incoming "2026-12-01T12:00:00Z"
                          "How are you? Send the report?")]
    (is (match? [{:summary "Send the report?"}]
                (follow-up/candidates locales [incoming] "2026-12-14T12:00:00Z")))))

(deftest summary-includes-visible-div-alongside-paragraph-signature-test
  (let [incoming (message "incoming" "thread-1" :incoming "2026-12-01T12:00:00Z"
                          "<div>Could you review the report?</div><p>Sent from my phone</p>")]
    (is (match? [{:summary "Could you review the report?"}]
                (follow-up/candidates locales [incoming] "2026-12-14T12:00:00Z")))))

(deftest summary-preserves-parent-div-text-with-nested-signature-test
  (let [incoming (message "incoming" "thread-1" :incoming "2026-12-01T12:00:00Z"
                          "<div>Could you review the report?<p>Sent from my phone</p></div>")
        candidate (first (follow-up/candidates locales [incoming] "2026-12-14T12:00:00Z"))]
    (is (= "Could you review the report?" (:summary candidate)))
    (is (= 1 (count (re-seq #"Could you review the report\?" (:reply-context candidate)))))))

(deftest summary-preserves-sibling-mixed-block-content-test
  (let [incoming (message "incoming" "thread-1" :incoming "2026-12-01T12:00:00Z"
                          (str "<div>Could you review the report?<p>Sent from my phone</p></div>"
                               "<ul><li>Use the latest attachment.</li></ul>"))]
    (is (match? [{:summary "Could you review the report?"}]
                (follow-up/candidates locales [incoming] "2026-12-14T12:00:00Z")))))

(deftest summary-uses-latest-unquoted-content-test
  (let [messages [(message "outgoing" "thread-1" :outgoing "2026-12-01T12:00:00Z"
                           "Could you send the documents?")
                  (message "incoming" "thread-1" :incoming "2026-12-02T12:00:00Z"
                           "<p>Here are the requested documents.</p><blockquote><p>Could you send the documents?</p></blockquote>")]]
    (is (match? [{:summary "Here are the requested documents."}]
                (follow-up/candidates locales messages "2026-12-14T12:00:00Z")))))

(deftest summary-skips-greeting-only-lines-test
  (let [messages [(message "outgoing" "thread-1" :outgoing "2026-12-01T12:00:00Z"
                           "Could you send the documents?")
                  (message "incoming" "thread-1" :incoming "2026-12-02T12:00:00Z"
                           "<p>Olá, Friend</p><p>Espero que esteja bem.</p><p>Here are the requested documents.</p><blockquote><p>Could you send the documents?</p></blockquote>")]]
    (is (match? [{:summary "Here are the requested documents."}]
                (follow-up/candidates locales messages "2026-12-14T12:00:00Z")))))

(deftest summary-keeps-a-request-on-a-greeting-line-test
  (let [incoming (message "incoming" "thread-1" :incoming "2026-12-01T12:00:00Z"
                          "<p>Hi, could you review this?</p>")]
    (is (match? [{:summary "Hi, could you review this?"}]
                (follow-up/candidates locales [incoming] "2026-12-14T12:00:00Z")))))

(deftest portuguese-request-uses-portuguese-reply-suggestion-test
  (let [portuguese [{:locale "pt-BR"
                     :question-patterns ["(?i)\\?"]
                     :direct-request-patterns ["(?i)\\b(?:pode|poderia|por favor|me avise)\\b"]
                     :automated-sender-patterns []
                     :automated-content-patterns []
                     :reply-suggestion "Agradeço pela sua mensagem. Vou analisar e retorno em breve."}]
        incoming (message "incoming" "thread-1" :incoming "2026-12-01T12:00:00Z"
                          "Pode me enviar o relatório?")]
    (is (match? [{:language "pt-BR"
                  :summary "Pode me enviar o relatório?"
                  :reply-suggestion "Agradeço pela sua mensagem. Vou analisar e retorno em breve."}]
                (follow-up/candidates portuguese [incoming] "2026-12-14T12:00:00Z")))))

(deftest transactional-receipts-are-not-follow-up-requests-test
  (let [receipt (assoc (message "receipt" "thread-1" :incoming "2026-12-01T12:00:00Z"
                                "Questions? Contact us.")
                       :subject "Payment Acknowledgment (233760687)")
        report (message "report" "thread-2" :incoming "2026-12-01T12:00:00Z"
                        "Could you send the report?")]
    (is (empty? (follow-up/candidates locales [receipt] "2026-12-14T12:00:00Z")))
    (is (match? [{:thread-id "thread-2" :subject "Report question"}]
                (follow-up/candidates locales [receipt report] "2026-12-14T12:00:00Z")))))

(deftest mixed-boilerplate-uses-the-dominant-message-language-test
  (let [both-locales (conj locales
                           {:locale "pt-BR"
                            :question-patterns ["(?i)\\?"]
                            :direct-request-patterns ["(?i)\\b(?:pode|poderia|por favor)\\b"]
                            :automated-sender-patterns []
                            :automated-content-patterns []
                            :language-patterns ["(?i)\\b(?:pode|obrigad[oa]|por favor)\\b"]
                            :reply-suggestion "Agradeço pela sua mensagem."})
        incoming (message "incoming" "thread-1" :incoming "2026-12-01T12:00:00Z"
                          "Pode me enviar o relatório? This is an English legal disclaimer.")]
    (is (match? [{:language "pt-BR" :reply-suggestion "Agradeço pela sua mensagem."}]
                (follow-up/candidates both-locales [incoming] "2026-12-14T12:00:00Z")))))

(deftest one-matching-request-or-question-pattern-is-enough-test
  (let [several-patterns [(assoc (first locales)
                                 :question-patterns ["(?i)\\?" "(?i)\\bany news\\b"]
                                 :direct-request-patterns ["(?i)\\bplease\\b" "(?i)\\blet me know\\b"])]]
    (doseq [body ["Please send the report." "Let me know about the report." "Is the report ready?"
                  "Any news about the report."]
            :let [incoming (message "incoming" "thread-1" :incoming "2026-12-01T12:00:00Z" body)]]
      (is (= [body]
             (mapv :summary (follow-up/candidates several-patterns [incoming] "2026-12-14T12:00:00Z")))
          body))))

(deftest a-summary-is-cut-only-beyond-240-characters-test
  (let [request (fn [length] (str "Could you " (apply str (repeat (- length 11) "a")) "?"))
        summary (fn [body]
                  (:summary (first (follow-up/candidates
                                    locales [(message "incoming" "thread-1" :incoming "2026-12-01T12:00:00Z" body)]
                                    "2026-12-14T12:00:00Z"))))]
    (is (= (request 240) (summary (request 240))))
    (is (= (str (subs (request 241) 0 239) "…") (summary (request 241))))))

(deftest reply-context-keeps-the-last-2000-characters-test
  (let [ending (apply str (repeat 2000 "b"))
        incoming (message "incoming" "thread-1" :incoming "2026-12-01T12:00:00Z"
                          (str "Could you send the report? " ending))]
    (is (= ending (:reply-context (first (follow-up/candidates locales [incoming] "2026-12-14T12:00:00Z")))))))

(deftest a-provider-without-a-mailbox-still-keeps-its-threads-apart-test
  (let [from-provider (fn [provider thread-id direction sent-at]
                        (assoc (message nil thread-id direction sent-at "Could you send the report?")
                               :provider provider))]
    (is (= [:gmail]
           (mapv (comp :provider :latest-message)
                 (follow-up/candidates locales
                                       [(from-provider :gmail nil :incoming "2026-12-01T12:00:00Z")
                                        (from-provider :proton nil :outgoing "2026-12-10T12:00:00Z")]
                                       "2026-12-14T12:00:00Z")))
        "a reply at another provider under the same subject answers nothing")
    (is (= 2 (count (set (map :thread-id
                              (follow-up/candidates locales
                                                    [(from-provider :gmail "shared" :incoming "2026-12-01T12:00:00Z")
                                                     (from-provider :proton "shared" :incoming "2026-12-02T12:00:00Z")]
                                                    "2026-12-14T12:00:00Z")))))
        "two providers can use the same native thread ID")))

(deftest a-thread-without-a-native-id-is-named-by-its-first-known-message-test
  (let [thread-id (fn [changes]
                    (:thread-id (first (follow-up/candidates
                                        locales
                                        [(merge (message "<own@example.invalid>" nil :incoming "2026-12-01T12:00:00Z"
                                                         "Could you send the report?")
                                                changes)]
                                        "2026-12-14T12:00:00Z"))))]
    (is (= "<first@example.invalid>"
           (thread-id {:in-reply-to ["<first@example.invalid>" "<second@example.invalid>"]})))
    (is (= "<own@example.invalid>" (thread-id {})))
    (doseq [blank [nil "" " "]]
      (is (= [:subject "report question" ["friend@example.com" "owner@example.com"]]
             (thread-id {:message-id blank}))
          (pr-str blank)))))

(deftest references-join-messages-whose-subjects-differ-test
  (let [question (message "<question@example.invalid>" nil :incoming "2026-12-01T12:00:00Z"
                          "Could you send the report?")
        answer (assoc (message "<answer@example.invalid>" nil :outgoing "2026-12-10T12:00:00Z" "Here it is.")
                      :subject "Attached document")]
    (is (= 1 (count (follow-up/candidates locales [question answer] "2026-12-14T12:00:00Z")))
        "nothing but a reference connects the two")
    (doseq [link [{:references ["<question@example.invalid>"]} {:in-reply-to "<question@example.invalid>"}]]
      (is (= [] (follow-up/candidates locales [question (merge answer link)] "2026-12-14T12:00:00Z"))
          (pr-str link)))))

(deftest blank-message-ids-never-join-unrelated-threads-test
  (let [question (message " " "thread-a" :incoming "2026-12-01T12:00:00Z" "Could you send the report?")
        unrelated (message " " "thread-b" :outgoing "2026-12-10T12:00:00Z" "Here is the report.")]
    (is (= ["thread-a"]
           (mapv :thread-id (follow-up/candidates locales [question unrelated] "2026-12-14T12:00:00Z"))))))
