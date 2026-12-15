(ns newsletter-unsubscribe.report-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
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
