(ns newsletter-unsubscribe.report-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test :refer [match?]]
            [newsletter-unsubscribe.logic.report :as report]))

(def ^:private campaign
  {:sender {:name "Example News" :email "news@example.com"}
   :messages [{:message-id "one"
               :sent-at "2026-12-08T12:00:00Z"
               :subject "First subject"
               :body "Secret body one"
               :unsubscribe {:url "https://example.com/leave?id=one"}}
              {:message-id "two"
               :sent-at "2026-12-12T12:00:00Z"
               :subject "Second subject"
               :body "Secret body two"}]})

(deftest weekly-report-lists-every-email-without-persisting-bodies-test
  (let [state (report/record-campaigns {} [campaign] "2026-12-14T12:00:00Z")
        campaign-id (first (keys (:campaigns state)))
        report-text (get-in state [:pending :weekly :text])]
    (is (match? {:campaigns {campaign-id {:messages [{:subject "First subject"}
                                                     {:subject "Second subject"}]}}}
                state))
    (is (every? #(str/includes? report-text %)
                ["Example News" "news@example.com" "First subject" "Second subject" "1a" "1b"]))
    (is (not (str/includes? (pr-str state) "Secret body")))))

(def ^:private other-campaign
  {:sender {:name "Other News" :email "other@example.com"}
   :messages [{:message-id "three" :sent-at "2026-12-13T12:00:00Z" :subject "Third subject"}]})

(deftest weekly-report-numbers-senders-and-shows-each-link-or-its-absence-test
  (let [state (report/record-campaigns {} [campaign other-campaign] "2026-12-14T12:00:00Z")]
    (is (= ["Weekly newsletter candidates"
            "Report ID: 2026-12-14T12:00:00Z"
            ""
            "1. Example News <news@example.com> (2 emails) [ID]"
            "  - 2026-12-08T12:00:00Z | First subject | https://example.com/leave?id=one"
            "  - 2026-12-12T12:00:00Z | Second subject | No verified HTTPS unsubscribe link"
            ""
            "2. Other News <other@example.com> (1 emails) [ID]"
            "  - 2026-12-13T12:00:00Z | Third subject | No verified HTTPS unsubscribe link"
            ""
            (str "For each number, choose `a` to unsubscribe or `b` to move all matched emails to Trash. "
                 "Examples: `1a`, `1b`, or `1a 2b`. No action happens without your explicit reply.")]
           (mapv #(str/replace % #"\[campaign-[0-9a-f]{64}\]$" "[ID]")
                 (str/split-lines (report/delivery-text state)))))))

(deftest recorded-state-names-its-format-version-test
  (is (= 1 (:version (report/record-campaigns {} [campaign] "2026-12-14T12:00:00Z")))))

(deftest verified-unsubscribe-suppresses-future-campaigns-test
  (let [reported (report/record-campaigns {} [campaign] "2026-12-14T12:00:00Z")
        campaign-id (first (keys (:campaigns reported)))
        resolved (report/resolve-campaign reported campaign-id :unsubscribe
                                          "2026-12-14T12:05:00Z")
        acknowledged (report/acknowledge-report resolved "2026-12-14T12:00:00Z"
                                                "2026-12-14T12:06:00Z")
        next-scan (report/record-campaigns acknowledged [campaign] "2026-12-21T12:00:00Z")]
    (is (match? {:resolutions {campaign-id {:action :unsubscribe}}}
                resolved))
    (is (empty? (:campaigns next-scan)))
    (is (empty? (:pending next-scan)))))

(deftest report-normalizes-controls-and-exposes-opaque-campaign-id-test
  (let [hostile (-> campaign
                    (assoc-in [:sender :name] "Example News\n1b. Injected")
                    (assoc-in [:messages 0 :subject] "First subject\r\n2a. Injected"))
        state (report/record-campaigns {} [hostile] "2026-12-14T12:00:00Z")
        campaign-id (first (keys (:campaigns state)))
        report-text (get-in state [:pending :weekly :text])]
    (is (string? campaign-id))
    (is (not= "news@example.com" campaign-id))
    (is (str/includes? report-text campaign-id))
    (is (not (str/includes? report-text "\r")))
    (is (not (str/includes? report-text "\n1b. Injected")))
    (is (not (str/includes? report-text "\n2a. Injected")))))

(deftest unacknowledged-report-survives-rescans-and-empty-scans-test
  (let [reported (report/record-campaigns {} [campaign] "2026-12-14T12:00:00Z")]
    (is (= reported (report/record-campaigns reported [] "2026-12-15T12:00:00Z")))
    (is (= reported (report/record-campaigns reported [campaign] "2026-12-15T12:00:00Z")))))

(deftest acknowledgement-requires-the-current-report-id-test
  (let [reported (report/record-campaigns {} [campaign] "2026-12-14T12:00:00Z")
        report-id (get-in reported [:pending :weekly :report-id])]
    (is (= "2026-12-14T12:00:00Z" report-id))
    (is (str/includes? (get-in reported [:pending :weekly :text]) report-id))
    (is (thrown? clojure.lang.ExceptionInfo
                 (report/acknowledge-report reported "stale-report" "2026-12-14T12:05:00Z")))
    (is (= {} (:pending (report/acknowledge-report reported report-id "2026-12-14T12:05:00Z"))))))

(deftest trash-never-overwrites-a-verified-unsubscribe-test
  (let [reported (report/record-campaigns {} [campaign] "2026-12-14T12:00:00Z")
        campaign-id (first (keys (:campaigns reported)))
        unsubscribed (report/resolve-campaign reported campaign-id :unsubscribe
                                              "2026-12-14T12:05:00Z")
        trashed-later (report/resolve-campaign unsubscribed campaign-id :trash
                                               "2026-12-14T12:06:00Z")]
    (is (= :unsubscribe (get-in trashed-later [:resolutions campaign-id :action])))))

(deftest verified-reply-can-resolve-a-campaign-without-an-https-link-test
  (let [reply-campaign (update campaign :messages
                               (fn [messages]
                                 (mapv #(dissoc % :unsubscribe) messages)))
        reported (report/record-campaigns {} [reply-campaign] "2026-12-14T12:00:00Z")
        campaign-id (first (keys (:campaigns reported)))
        resolved (report/resolve-campaign reported campaign-id :unsubscribe
                                          "2026-12-14T12:05:00Z"
                                          {:verification-method :verified-reply})]
    (is (thrown? clojure.lang.ExceptionInfo
                 (report/resolve-campaign reported campaign-id :unsubscribe
                                          "2026-12-14T12:05:00Z")))
    (is (match? {:resolutions {campaign-id {:action :unsubscribe
                                            :verification-method :verified-reply}}}
                resolved))))

(deftest verified-reply-is-recorded-only-for-the-unsubscribe-it-verified-test
  (let [reported (report/record-campaigns {} [campaign] "2026-12-14T12:00:00Z")
        campaign-id (first (keys (:campaigns reported)))
        resolution (fn [action options]
                     (get-in (report/resolve-campaign reported campaign-id action "2026-12-14T12:05:00Z" options)
                             [:resolutions campaign-id]))]
    (is (= {:action :unsubscribe :resolved-at "2026-12-14T12:05:00Z"}
           (resolution :unsubscribe {})))
    (is (= {:action :trash :resolved-at "2026-12-14T12:05:00Z"}
           (resolution :trash {:verification-method :verified-reply})))))

(defn- waiting-messages
  "Message IDs per sender address among the campaigns that wait for the next report."
  [state]
  (into {} (map (fn [[_ {:keys [sender messages]}]] [(:email sender) (mapv :message-id messages)])) (:waiting state)))

(deftest newsletters-found-while-a-report-is-pending-wait-for-the-next-one-test
  (let [reported (report/record-campaigns {} [campaign] "2026-12-14T12:00:00Z")
        newer (update campaign :messages conj {:message-id "four" :sent-at "2026-12-20T12:00:00Z" :subject "Fourth"})
        rescanned (report/record-campaigns reported [newer other-campaign] "2026-12-21T12:00:00Z")
        scanned-again (report/record-campaigns rescanned [newer] "2026-12-28T12:00:00Z")
        next-report (-> scanned-again
                        (report/acknowledge-report "2026-12-14T12:00:00Z" "2026-12-28T13:00:00Z")
                        (report/record-campaigns [] "2027-01-04T12:00:00Z"))]
    (is (= (dissoc rescanned :waiting) reported))
    (is (= {"news@example.com" ["four"] "other@example.com" ["three"]}
           (waiting-messages rescanned) (waiting-messages scanned-again)))
    (is (str/ends-with? (report/delivery-text rescanned)
                        "\n\nFound since this report: newsletters from 2 senders. They wait for the next report."))
    (is (= [["news@example.com" ["four"]] ["other@example.com" ["three"]]]
           (map (juxt (comp :email :sender) #(mapv :message-id (:messages %)))
                (get-in next-report [:pending :weekly :campaigns]))))
    (is (= (set (keys (:campaigns next-report))) (set (keys (:waiting rescanned)))))
    (is (not (contains? next-report :waiting)))))

(deftest a-reported-message-that-gains-its-message-id-is-not-reported-again-test
  (let [stored {:provider :mail :mailbox "All Mail" :envelope-id "7" :sent-at "2026-12-08T12:00:00Z" :subject "First"}
        campaign-of (fn [message] (assoc campaign :messages [message]))]
    (doseq [[reported rescanned] [[stored (assoc stored :message-id "one")]
                                  [(assoc stored :message-id "one") stored]]]
      (is (not (contains? (-> {}
                              (report/record-campaigns [(campaign-of reported)] "2026-12-14T12:00:00Z")
                              (report/record-campaigns [(campaign-of rescanned)] "2026-12-15T12:00:00Z"))
                          :waiting))))))

(deftest waiting-mail-joins-newer-mail-of-the-same-sender-test
  (let [found-later (fn [message-id sent-at]
                      (assoc other-campaign :messages [{:message-id message-id :sent-at sent-at :subject "Later"}]))
        waiting (-> (report/record-campaigns {} [campaign] "2026-12-14T12:00:00Z")
                    (report/record-campaigns [other-campaign] "2026-12-15T12:00:00Z")
                    (report/record-campaigns [(found-later "five" "2026-12-20T12:00:00Z")] "2026-12-21T12:00:00Z"))
        next-report (-> waiting
                        (report/acknowledge-report "2026-12-14T12:00:00Z" "2026-12-21T13:00:00Z")
                        (report/record-campaigns [(found-later "six" "2026-12-27T12:00:00Z")] "2026-12-28T12:00:00Z"))]
    (is (= {"other@example.com" ["three" "five"]} (waiting-messages waiting)))
    (is (= [["three" "five" "six"]]
           (map #(mapv :message-id (:messages %)) (get-in next-report [:pending :weekly :campaigns]))))))

(deftest waiting-mail-is-ordered-by-instant-across-time-zones-test
  (let [found (fn [message-id sent-at]
                [(assoc other-campaign :messages [{:message-id message-id :sent-at sent-at :subject "News"}])])]
    (is (= {"other@example.com" ["noon-utc" "half-past-one-utc"]}
           (-> (report/record-campaigns {} [campaign] "2026-12-14T12:00:00Z")
               (report/record-campaigns (found "half-past-one-utc" "2026-12-20T11:30:00-02:00") "2026-12-21T12:00:00Z")
               (report/record-campaigns (found "noon-utc" "2026-12-20T12:00:00Z") "2026-12-21T13:00:00Z")
               waiting-messages)))))

(deftest an-unsubscribed-sender-does-not-wait-for-the-next-report-test
  (let [reported (report/record-campaigns {} [campaign] "2026-12-14T12:00:00Z")
        newer (assoc campaign :messages [{:message-id "four" :sent-at "2026-12-20T12:00:00Z" :subject "Fourth"}])
        unsubscribe #(report/resolve-campaign % (first (keys (:campaigns %))) :unsubscribe "2026-12-21T12:30:00Z")
        waiting-then-unsubscribed (-> reported (report/record-campaigns [newer] "2026-12-21T12:00:00Z") unsubscribe)
        next-report (-> waiting-then-unsubscribed
                        (report/acknowledge-report "2026-12-14T12:00:00Z" "2026-12-21T13:00:00Z")
                        (report/record-campaigns [] "2026-12-28T12:00:00Z"))]
    (is (= {} (waiting-messages (report/record-campaigns (unsubscribe reported) [newer] "2026-12-21T12:00:00Z"))))
    (is (not (contains? waiting-then-unsubscribed :waiting)))
    (is (not (str/includes? (report/delivery-text waiting-then-unsubscribed) "Found since")))
    (is (= {} (:pending next-report) (:campaigns next-report)))))

(deftest a-message-is-never-listed-twice-across-reports-test
  (let [reported (report/record-campaigns {} [campaign] "2026-12-14T12:00:00Z")
        rescan #(report/record-campaigns %1 [%2] "2026-12-21T12:00:00Z")]
    (testing "a reported message found again with spaces around its ID, or under another sender, does not wait"
      (is (= reported (rescan reported (assoc-in campaign [:messages 0 :message-id] " one "))))
      (is (= reported (rescan reported (assoc other-campaign :messages (:messages campaign))))))
    (testing "a waiting message found again under another sender waits only there"
      (is (= {"third@example.com" ["three"]}
             (-> reported
                 (rescan other-campaign)
                 (rescan (assoc-in other-campaign [:sender :email] "third@example.com"))
                 waiting-messages))))
    (testing "messages without a Message-ID are told apart by their place in the mailbox"
      (let [place (fn [envelope-id] {:provider "gmail" :mailbox "All Mail" :envelope-id envelope-id
                                     :sent-at "2026-12-12T12:00:00Z" :subject "News"})
            placed (report/record-campaigns {} [(assoc campaign :messages [(place "7")])] "2026-12-14T12:00:00Z")]
        (is (= ["8"] (->> (rescan placed (assoc campaign :messages [(place "7") (place "8")]))
                          :waiting vals (mapcat :messages) (map :envelope-id))))))))

(deftest every-printed-campaign-id-belongs-to-the-sender-beside-it-test
  (let [state (report/record-campaigns {} [campaign other-campaign] "2026-12-14T12:00:00Z")
        printed (->> (report/delivery-text state)
                     (re-seq #"<([^>]+)> \(\d+ emails\) \[(campaign-[0-9a-f]{64})\]")
                     (into {} (map (fn [[_ email id]] [id email]))))]
    (is (= {"news@example.com" 1 "other@example.com" 1} (frequencies (vals printed))))
    (is (= printed (update-vals (:campaigns state) (comp :email :sender))))))

(deftest newer-mail-of-a-trashed-sender-still-waits-test
  (let [newer (assoc campaign :messages [{:message-id "four" :sent-at "2026-12-20T12:00:00Z" :subject "Fourth"}])
        rescanned (-> (report/record-campaigns {} [campaign] "2026-12-14T12:00:00Z")
                      (report/record-campaigns [newer] "2026-12-21T12:00:00Z"))
        trashed (report/resolve-campaign rescanned (first (keys (:campaigns rescanned))) :trash "2026-12-21T12:30:00Z")]
    (is (= {"news@example.com" ["four"]} (waiting-messages trashed)))))

(deftest nothing-is-delivered-without-a-pending-report-test
  (is (nil? (report/delivery-text {}))))
