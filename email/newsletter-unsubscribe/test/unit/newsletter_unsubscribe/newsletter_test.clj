(ns newsletter-unsubscribe.newsletter-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [newsletter-unsubscribe.logic.newsletter :as newsletter]))

(def ^:private locales
  [{:locale "en-US"
    :unsubscribe-patterns ["(?i)\\bunsubscribe\\b"]}])

(defn- newsletter-message
  [message-id sent-at subject]
  {:message-id message-id
   :sent-at sent-at
   :subject subject
   :from {:name "Example News" :email "news@example.com"}
   :headers {"list-unsubscribe" (str "<https://example.com/leave?id=" message-id ">")}
   :body "News updates. Unsubscribe anytime."})

(deftest sender-with-two-newsletters-inside-one-week-is-a-candidate-test
  (let [messages [(newsletter-message "one" "2026-12-08T12:00:00Z" "First")
                  (newsletter-message "two" "2026-12-12T12:00:00Z" "Second")
                  (assoc (newsletter-message "three" "2026-12-12T12:00:00Z" "Monthly")
                         :from {:name "Monthly News" :email "monthly@example.com"})]]
    (is (match? [{:sender {:email "news@example.com"}
                  :messages [{:subject "First"} {:subject "Second"
                                                 :unsubscribe {:url "https://example.com/leave?id=two"
                                                               :source :list-unsubscribe}}]}]
                (newsletter/campaigns locales messages "2026-12-14T12:00:00Z")))))

(deftest duplicate-provider-copies-do-not-create-a-false-frequency-match-test
  (let [first-copy (newsletter-message "one" "2026-12-08T12:00:00Z" "First")
        second-message (newsletter-message "two" "2026-12-12T12:00:00Z" "Second")]
    (is (match? [{:messages [{:message-id "one"} {:message-id "two"}]}]
                (newsletter/campaigns locales [first-copy first-copy second-message]
                                      "2026-12-14T12:00:00Z")))))

(deftest a-copy-without-its-message-id-is-still-the-same-message-test
  (let [stored-at (fn [message envelope-id]
                    (assoc message :provider :mail :mailbox "All Mail" :envelope-id envelope-id))
        named (stored-at (newsletter-message "one" "2026-12-08T12:00:00Z" "First") "7")
        candidates (fn [messages]
                     (mapcat :messages (newsletter/campaigns locales messages "2026-12-14T12:00:00Z")))]
    (doseq [missing-id [nil "" " "]
            :let [unnamed (assoc named :message-id missing-id)]
            copies [[named unnamed] [unnamed named]]]
      (is (empty? (candidates copies)) "one message is not two")
      (is (= ["one" "two"]
             (map :message-id
                  (candidates (conj copies (stored-at (newsletter-message "two" "2026-12-09T12:00:00Z" "Second") "8")))))))
    (is (= ["one"]
           (->> [["one" "Unsubscribe Z"] [1 "Unsubscribe A"]]
                (map (fn [[message-id body]]
                       (into (array-map :body body) (assoc (dissoc named :body :mailbox) :message-id message-id))))
                (#(newsletter/campaigns locales % "2026-12-14T12:00:00Z" {:minimum-messages-per-window 1}))
                (mapcat :messages)
                (map :message-id)))
        "an ID that is not text gives way to the copy's")
    (is (= 2 (count (candidates [(assoc named :message-id nil) (assoc named :message-id nil :envelope-id "8")]))))))

(deftest a-reused-envelope-never-joins-different-messages-test
  (let [named (assoc (newsletter-message "one" "2026-12-08T12:00:00Z" "First")
                     :provider :mail :mailbox "All Mail" :envelope-id "7")
        unnamed (assoc named :message-id nil)
        found (fn [messages]
                (->> (newsletter/campaigns locales messages "2026-12-14T12:00:00Z" {:minimum-messages-per-window 1})
                     (mapcat :messages)
                     (map (juxt :message-id (comp :email :from) :sent-at :subject))
                     frequencies))]
    (doseq [difference [{:provider :other} {:mailbox "Archive"} {:envelope-id "8"} {:envelope-id nil :message-id "two"}
                        {:from {:name "Other" :email "other@example.com"}} {:sent-at "2026-12-09T12:00:00Z"}
                        {:subject "Second"}]
            :let [other (merge unnamed difference)]]
      (is (= (frequencies [["one" "news@example.com" "2026-12-08T12:00:00Z" "First"]
                           ((juxt :message-id (comp :email :from) :sent-at :subject) other)])
             (found [named other]))
          (pr-str difference)))
    (is (= {["one" "news@example.com" "2026-12-08T12:00:00Z" "First"] 1
            ["two" "news@example.com" "2026-12-08T12:00:00Z" "First"] 1
            [nil "news@example.com" "2026-12-08T12:00:00Z" "First"] 1}
           (found [named (assoc named :message-id "two") unnamed]))
        "two Message-IDs leave the unnamed copy on its own")))

(deftest messages-without-valid-dates-are-skipped-test
  (let [undated (assoc (newsletter-message "undated" "2026-12-08T12:00:00Z" "Undated")
                       :sent-at nil)]
    (is (empty? (newsletter/campaigns locales [undated] "2026-12-14T12:00:00Z")))))

(deftest future-dated-messages-cannot-create-a-campaign-test
  (let [messages [(newsletter-message "future-one" "2026-12-15T12:00:00Z" "Future one")
                  (newsletter-message "future-two" "2026-12-18T12:00:00Z" "Future two")]]
    (is (empty? (newsletter/campaigns locales messages "2026-12-14T12:00:00Z")))))

(deftest malformed-senders-do-not-abort-the-sweep-test
  (let [messages [(newsletter-message "one" "2026-12-08T12:00:00Z" "First")
                  (newsletter-message "two" "2026-12-12T12:00:00Z" "Second")
                  (assoc (newsletter-message "broken" "2026-12-12T12:00:00Z" "Broken")
                         :from nil)
                  (assoc-in (newsletter-message "numeric" "2026-12-12T12:00:00Z" "Numeric")
                            [:from :email] 42)]]
    (is (match? [{:sender {:email "news@example.com"}
                  :messages [{:message-id "one"} {:message-id "two"}]}]
                (newsletter/campaigns locales messages "2026-12-14T12:00:00Z")))))

(deftest divergent-duplicates-merge-valid-metadata-in-any-order-test
  (let [broken (assoc (newsletter-message "shared" "2026-12-12T12:00:00Z" "Shared")
                      :sent-at nil :headers {} :body "Unsubscribe")
        complete (assoc (newsletter-message "shared" "2026-12-12T12:00:00Z" "Shared")
                        :headers {}
                        :body "<a href=\"https://example.com/leave?id=shared\">Unsubscribe</a>")
        other (newsletter-message "other" "2026-12-08T12:00:00Z" "Other")]
    (doseq [messages [[broken complete other] [complete broken other]]]
      (is (match? [{:messages [{:message-id "other"}
                               {:message-id "shared"
                                :sent-at "2026-12-12T12:00:00Z"
                                :unsubscribe {:url "https://example.com/leave?id=shared"}}]}]
                  (newsletter/campaigns locales messages "2026-12-14T12:00:00Z"))))))

(deftest conflicting-copies-keep-the-same-subject-in-any-order-test
  (let [alpha (newsletter-message "shared" "2026-12-12T12:00:00Z" "Alpha")
        beta (newsletter-message "shared" "2026-12-12T12:00:00Z" "Beta")
        other (newsletter-message "other" "2026-12-08T12:00:00Z" "Other")]
    (doseq [messages [[alpha beta other] [beta alpha other]]]
      (is (match? [{:messages [{:message-id "other"} {:message-id "shared" :subject "Alpha"}]}]
                  (newsletter/campaigns locales messages "2026-12-14T12:00:00Z"))))))

(deftest fields-missing-from-one-copy-come-from-the-other-test
  (doseq [missing [nil "  "]
          sent-at ["2026-12-12T11:00:00Z" "2026-12-12T13:00:00Z"]]
    (let [complete (newsletter-message "shared" "2026-12-12T12:00:00Z" "Shared")
          partial-copy (assoc complete :sent-at sent-at :subject missing :from missing)
          other (newsletter-message "other" "2026-12-08T12:00:00Z" "Other")]
      (is (match? [{:sender {:name "Example News" :email "news@example.com"}
                    :messages [{:message-id "other"} {:message-id "shared" :subject "Shared"}]}]
                  (newsletter/campaigns locales [partial-copy complete other] "2026-12-14T12:00:00Z"))
          (pr-str missing sent-at)))))

(deftest equal-folder-local-ids-from-different-providers-stay-distinct-test
  (let [gmail (assoc (newsletter-message "unused" "2026-12-08T12:00:00Z" "Gmail")
                     :message-id nil :provider :gmail :mailbox "All Mail" :envelope-id "7")
        proton (assoc (newsletter-message "unused" "2026-12-12T12:00:00Z" "Proton")
                      :message-id nil :provider :proton :mailbox "All Mail" :envelope-id "7")]
    (is (match? [{:messages [{:provider :gmail} {:provider :proton}]}]
                (newsletter/campaigns locales [gmail proton] "2026-12-14T12:00:00Z")))))

(deftest sender-addresses-are-canonicalized-before-grouping-and-hashing-test
  (let [spaced (assoc-in (newsletter-message "one" "2026-12-08T12:00:00Z" "First")
                         [:from :email] " news@example.com ")
        uppercase (assoc-in (newsletter-message "two" "2026-12-12T12:00:00Z" "Second")
                            [:from :email] "NEWS@example.com")]
    (is (match? [{:sender {:email "news@example.com"}
                  :messages [{:message-id "one"} {:message-id "two"}]}]
                (newsletter/campaigns locales [spaced uppercase] "2026-12-14T12:00:00Z")))))

(deftest configured-notification-senders-are-excluded-test
  (doseq [sender-email ["messaging-digest-noreply@linkedin.com"
                        "noreply-accounts@google.com"]]
    (let [messages [(assoc-in (newsletter-message "one" "2026-12-08T12:00:00Z" "First")
                              [:from :email] sender-email)
                    (assoc-in (newsletter-message "two" "2026-12-12T12:00:00Z" "Second")
                              [:from :email] sender-email)]]
      (is (empty? (newsletter/campaigns locales messages "2026-12-14T12:00:00Z"
                                        {:excluded-senders #{sender-email}}))
          sender-email))))

(deftest configured-sender-exclusions-match-case-insensitively-test
  (doseq [sender-email ["news@example.com" "NEWS@EXAMPLE.COM"]]
    (let [messages [(assoc-in (newsletter-message "one" "2026-12-08T12:00:00Z" "First")
                              [:from :email] sender-email)
                    (assoc-in (newsletter-message "two" "2026-12-12T12:00:00Z" "Second")
                              [:from :email] sender-email)]]
      (is (empty? (newsletter/campaigns locales messages "2026-12-14T12:00:00Z"
                                        {:excluded-senders #{"NEWS@EXAMPLE.COM"}}))
          sender-email))))

(deftest onboarding-sequence-started-by-welcome-is-excluded-test
  (let [onboarding-locales (mapv #(assoc % :onboarding-subject-patterns ["(?i)^\\s*welcome\\b"])
                                 locales)
        messages [(newsletter-message "welcome" "2026-12-01T12:00:00Z" "Welcome to Example")
                  (newsletter-message "setup" "2026-12-02T12:00:00Z" "Set up your first project")
                  (newsletter-message "tips" "2026-12-05T12:00:00Z" "Tips for your new workspace")]]
    (is (empty? (newsletter/campaigns onboarding-locales messages "2026-12-14T12:00:00Z")))))

(deftest newsletters-after-the-onboarding-window-remain-candidates-test
  (let [onboarding-locales (mapv #(assoc % :onboarding-subject-patterns ["(?i)^\\s*welcome\\b"])
                                 locales)
        messages [(newsletter-message "welcome" "2026-12-01T12:00:00Z" "Welcome to Example")
                  (newsletter-message "setup" "2026-12-02T12:00:00Z" "Set up your first project")
                  (newsletter-message "news-one" "2026-12-20T12:00:00Z" "December news")
                  (newsletter-message "news-two" "2026-12-22T12:00:00Z" "More December news")]]
    (is (match? [{:messages [{:message-id "news-one"} {:message-id "news-two"}]}]
                (newsletter/campaigns onboarding-locales messages "2026-12-28T12:00:00Z")))))

(deftest blank-rfc-ids-fall-back-to-scoped-envelope-identity-test
  (let [first-message (assoc (newsletter-message "unused" "2026-12-08T12:00:00Z" "First")
                             :message-id "" :provider :gmail :mailbox "All Mail" :envelope-id "one")
        second-message (assoc (newsletter-message "unused" "2026-12-12T12:00:00Z" "Second")
                              :message-id "" :provider :gmail :mailbox "All Mail" :envelope-id "two")]
    (is (match? [{:messages [{:envelope-id "one"} {:envelope-id "two"}]}]
                (newsletter/campaigns locales [first-message second-message]
                                      "2026-12-14T12:00:00Z")))))

(deftest commented-and-attribute-only-unsubscribe-text-does-not-form-campaigns-test
  (let [commented (assoc (newsletter-message "commented" "2026-12-08T12:00:00Z" "Commented")
                         :headers {} :body "<!-- Unsubscribe -->")
        attribute-only (assoc (newsletter-message "attribute" "2026-12-12T12:00:00Z" "Attribute")
                              :headers {} :body "<p data-href=\"https://example.com/unsubscribe\">News</p>")]
    (is (empty? (newsletter/campaigns locales [commented attribute-only]
                                      "2026-12-14T12:00:00Z")))))

(deftest minimum-one-includes-every-newsletter-inside-the-lookback-test
  (let [single (newsletter-message "single" "2026-12-12T12:00:00Z" "Single")]
    (is (match? [{:sender {:name "Example News" :email "news@example.com"}
                  :messages [{:message-id "single"}]}]
                (newsletter/campaigns locales [single] "2026-12-14T12:00:00Z"
                                      {:lookback-days 28
                                       :frequency-window-days 7
                                       :minimum-messages-per-window 1})))))

(deftest frequency-window-and-lookback-are-configurable-test
  (let [messages [(newsletter-message "one" "2026-12-08T12:00:00Z" "First")
                  (newsletter-message "two" "2026-12-12T12:00:00Z" "Second")]
        options {:lookback-days 7 :frequency-window-days 3 :minimum-messages-per-window 2}]
    (is (empty? (newsletter/campaigns locales messages "2026-12-14T12:00:00Z" options)))
    (is (match? [{:messages [{:message-id "one"} {:message-id "two"}]}]
                (newsletter/campaigns locales messages "2026-12-14T12:00:00Z"
                                      (assoc options :frequency-window-days 4))))))

(deftest duplicate-dates-sort-by-instant-not-string-representation-test
  (let [later-instant (newsletter-message "shared" "2026-12-12T12:00:00-03:00" "Later")
        earlier-instant (newsletter-message "shared" "2026-12-12T13:00:00Z" "Earlier")
        other (newsletter-message "other" "2026-12-08T12:00:00Z" "Other")]
    (is (match? [{:messages [{:message-id "other"}
                             {:message-id "shared" :sent-at "2026-12-12T13:00:00Z"}]}]
                (newsletter/campaigns locales [later-instant earlier-instant other]
                                      "2026-12-14T12:00:00Z")))))

(deftest zero-or-negative-scan-options-are-rejected-test
  (doseq [options [{:lookback-days 0}
                   {:frequency-window-days 0}
                   {:minimum-messages-per-window 0}
                   {:minimum-messages-per-window -1}
                   {:onboarding-window-days 0}]]
    (is (thrown? clojure.lang.ExceptionInfo
                 (newsletter/campaigns locales [] "2026-12-14T12:00:00Z" options)))))
