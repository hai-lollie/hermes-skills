(ns newsletter-unsubscribe.cli-config-test
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is use-fixtures]]
            [newsletter-unsubscribe.logic.report :as report]
            [newsletter-unsubscribe.plugin.campaign-store :as store]
            [newsletter-unsubscribe.plugin.cli :as cli]
            [newsletter-unsubscribe.workspace :as workspace]))

(use-fixtures :once workspace/delete-workspaces-fixture)

(deftest effective-config-lookback-drives-reader-search-test
  (let [workspace (workspace/workspace! "newsletter-cli-config-test")
        config-file (str workspace "/config.edn")
        reader-config (str workspace "/reader/config.edn")
        search-code (str "(println (if (clojure.string/includes? (first *command-line-args*) \"date:60d\") "
                         "\"[{\\\"id\\\":\\\"one\\\"}]\" \"[]\"))")
        reader {:providers {:command-test {:type :command
                                           :mailbox "All Mail"
                                           :timeout-ms 20000
                                           :search-command ["bb" "-e" search-code "{query-terms}" "{page}"]
                                           :read-command ["bb" "-e" "(println \"{\\\"id\\\":\\\"one\\\",\\\"from\\\":{\\\"email\\\":\\\"news@example.com\\\"}}\")"]}}
                :staging-dir (str workspace "/staging")}
        settings {:lookback-days 60
                  :frequency-window-days 7
                  :minimum-messages-per-window 2
                  :locale-files []
                  :messages-dir (str workspace "/messages")
                  :state-file (str workspace "/campaigns.edn")
                  :mail {:reader-config reader-config
                         :providers [:command-test]
                         :query-terms ["unsubscribe"]
                         :max-envelopes 500}}]
    (io/make-parents reader-config)
    (spit reader-config (pr-str reader))
    (spit config-file (pr-str settings))
    (is (= {:messages-written 1 :errors [] :coverage [] :awaiting-staging []}
           (edn/read-string
            (with-out-str
              (cli/main! {:command :fetch :config config-file})))))))

(deftest shipped-excluded-notification-senders-reach-scan-test
  (let [workspace (workspace/workspace! "newsletter-cli-exclusions-test")
        project-directory (System/getProperty "user.dir")
        shipped-settings (edn/read-string (slurp "config.edn"))
        config-file (str workspace "/config.edn")
        messages-directory (str workspace "/messages")
        state-file (str workspace "/campaigns.edn")
        settings {:locale-files [(str project-directory "/src/newsletter_unsubscribe/en_us.edn")]
                  :messages-dir messages-directory
                  :state-file state-file
                  :excluded-senders (:excluded-senders shipped-settings)}
        message (fn [message-id envelope-id sender-email]
                  {:provider :command-test
                   :mailbox "All Mail"
                   :envelope-id envelope-id
                   :message-id message-id
                   :sent-at "2026-12-12T12:00:00Z"
                   :subject "Synthetic notification"
                   :from {:name "Synthetic" :email sender-email}
                   :headers {"list-unsubscribe" (str "<https://example.com/leave?id=" message-id ">")}
                   :body "Unsubscribe"})
        excluded-messages (for [[sender-email prefix] [["messaging-digest-noreply@linkedin.com" "linkedin"]
                                                       ["noreply-accounts@google.com" "google"]]
                                copy ["one" "two"]]
                            (message (str prefix "-" copy) (str prefix "-" copy) sender-email))
        included-messages (for [copy ["one" "two"]]
                            (message (str "news-" copy) (str "news-" copy) "news@example.com"))]
    (spit config-file (pr-str settings))
    (store/write-messages! messages-directory (into [] (concat excluded-messages included-messages)))
    (cli/main! {:command :scan :config config-file :at "2026-12-14T12:00:00Z"})
    (is (= #{"news@example.com"}
           (into #{}
                 (map (comp :email :sender))
                 (vals (:campaigns (store/read-state! state-file))))))))

(deftest shipped-onboarding-rules-reach-scan-test
  (let [workspace (workspace/workspace! "newsletter-cli-onboarding-test")
        project-directory (System/getProperty "user.dir")
        shipped-settings (edn/read-string (slurp "config.edn"))
        config-file (str workspace "/config.edn")
        messages-directory (str workspace "/messages")
        state-file (str workspace "/campaigns.edn")
        settings {:locale-files [(str project-directory "/src/newsletter_unsubscribe/en_us.edn")
                                 (str project-directory "/src/newsletter_unsubscribe/pt_br.edn")]
                  :messages-dir messages-directory
                  :state-file state-file
                  :onboarding-window-days (:onboarding-window-days shipped-settings)}
        message (fn [message-id subject sent-at sender-email]
                  {:provider :command-test
                   :mailbox "All Mail"
                   :envelope-id message-id
                   :message-id message-id
                   :sent-at sent-at
                   :subject subject
                   :from {:name "Synthetic" :email sender-email}
                   :headers {"list-unsubscribe" (str "<https://example.com/leave?id=" message-id ">")}
                   :body "Unsubscribe. Descadastrar."})
        messages [(message "welcome" "Bem-vindo à Avenue." "2026-12-02T12:00:00Z"
                           "avenue@example.com")
                  (message "next" "Agora você é um cidadão global" "2026-12-03T12:00:00Z"
                           "avenue@example.com")
                  (message "start" "Get Copilot started in your Org" "2026-12-02T12:00:00Z"
                           "github@example.com")
                  (message "tips" "Some tips for success with onboarding" "2026-12-07T12:00:00Z"
                           "github@example.com")]]
    (spit config-file (pr-str settings))
    (store/write-messages! messages-directory messages)
    (cli/main! {:command :scan :config config-file :at "2026-12-14T12:00:00Z"})
    (is (empty? (:campaigns (store/read-state! state-file))))))

(deftest verified-reply-option-reaches-campaign-resolution-test
  (let [workspace (workspace/workspace! "newsletter-cli-reply-test")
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
