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
    (is (match? [{:messages [{:message-id "single"}]}]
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
                   {:minimum-messages-per-window -1}]]
    (is (thrown? clojure.lang.ExceptionInfo
                 (newsletter/campaigns locales [] "2026-12-14T12:00:00Z" options)))))
