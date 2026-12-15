(ns newsletter-unsubscribe.cli-config-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
            [newsletter-unsubscribe.logic.report :as report]
            [newsletter-unsubscribe.plugin.campaign-store :as store]
            [newsletter-unsubscribe.plugin.cli :as cli])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(deftest effective-config-lookback-drives-command-search-test
  (let [workspace (str (Files/createTempDirectory "newsletter-cli-config-test" (make-array FileAttribute 0)))
        config-file (str workspace "/config.edn")
        providers-file (str workspace "/providers.edn")
        search-code (str "(require '[clojure.data.json :as json]) "
                         "(let [query (json/read-str (first *command-line-args*) :key-fn keyword)] "
                         "(println (if (= 60 (:lookback-days query)) "
                         "\"[{\\\"id\\\":\\\"one\\\"}]\" \"[]\")))")
        providers {:lookback-days 28
                   :query-terms []
                   :providers [{:id :command-test
                                :type :command
                                :mailbox "All Mail"
                                :search-command ["bb" "-e" search-code "{query}"]
                                :read-command ["bb" "-e" "(println \"{\\\"id\\\":\\\"one\\\"}\")"]}]}
        settings {:lookback-days 60
                  :frequency-window-days 7
                  :minimum-messages-per-window 2
                  :locale-files []
                  :messages-dir (str workspace "/messages")
                  :state-file (str workspace "/campaigns.edn")}]
    (spit config-file (pr-str settings))
    (spit providers-file (pr-str providers))
    (is (= {:messages-written 1 :errors [] :mcp-providers []}
           (edn/read-string
            (with-out-str
              (cli/main! {:command :fetch :config config-file :providers providers-file})))))))

(deftest verified-reply-option-reaches-campaign-resolution-test
  (let [workspace (str (Files/createTempDirectory "newsletter-cli-reply-test" (make-array FileAttribute 0)))
        config-file (str workspace "/config.edn")
        state-file (str workspace "/campaigns.edn")
        settings {:locale-files []
                  :messages-dir (str workspace "/messages")
                  :state-file state-file}
        state (report/record-campaigns {} [{:sender {:name "Example" :email "news@example.com"}
                                            :messages [{:message-id "one" :subject "News"}]}]
                                       "2026-12-14T12:00:00Z")
        campaign-id (first (keys (:campaigns state)))]
    (spit config-file (pr-str settings))
    (store/save-state! state-file state)
    (is (= {:resolved true}
           (edn/read-string
            (with-out-str
              (cli/main! {:command :resolve :config config-file :campaign-id campaign-id
                          :action :unsubscribe :verification-method :verified-reply
                          :at "2026-12-14T12:05:00Z"})))))
    (is (= :verified-reply
           (get-in (store/read-state! state-file)
                   [:resolutions campaign-id :verification-method])))))
