(ns newsletter-unsubscribe.cli-config-test
  (:require [babashka.process :as process]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [newsletter-unsubscribe.logic.report :as report]
            [newsletter-unsubscribe.plugin.campaign-store :as store]
            [newsletter-unsubscribe.plugin.cli :as cli]
            [newsletter-unsubscribe.plugin.config :as config]
            [newsletter-unsubscribe.workspace :as workspace])
  (:import [java.time Instant]))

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

(defn- config-directory!
  "A workspace holding a public config.edn and, when given, a config.local.edn."
  [public-settings local-settings]
  (let [directory (workspace/workspace! "newsletter-config")]
    (spit (str directory "/config.edn") (pr-str public-settings))
    (when local-settings
      (spit (str directory "/config.local.edn") (pr-str local-settings)))
    directory))

(def ^:private public-settings
  {:messages-dir "/srv/newsletter/messages"
   :state-file "/srv/newsletter/campaigns.edn"
   :schedule {:timezone "America/Sao_Paulo" :weekdays [:monday] :times ["09:00"]}})

(deftest local-settings-override-public-values-and-keep-nested-siblings-test
  (let [directory (config-directory! public-settings {:schedule {:times ["10:00"]}})]
    (is (= {:timezone "America/Sao_Paulo" :weekdays [:monday] :times ["10:00"]}
           (:schedule (config/load-config! (str directory "/config.edn")))))))

(deftest a-local-nil-switches-off-a-public-section-test
  (let [directory (config-directory! public-settings {:schedule nil})]
    (is (nil? (:schedule (config/load-config! (str directory "/config.edn")))))))

(defn- messages-dir-in-environment
  "The :messages-dir that load-config! resolves in a separate bb process with this environment."
  [config-file environment]
  (let [program (pr-str `(do (require 'newsletter-unsubscribe.plugin.config)
                             (prn (:messages-dir
                                   (newsletter-unsubscribe.plugin.config/load-config! ~config-file)))))
        outcome (process/shell {:out :string :err :string :continue true
                                :env (merge {"PATH" (System/getenv "PATH")} environment)}
                               "bb" "-cp" (str (System/getProperty "user.dir") "/src") "-e" program)]
    (when (zero? (:exit outcome))
      (edn/read-string (:out outcome)))))

(deftest hermes-home-placeholder-follows-the-environment-test
  (let [directory (config-directory! {:messages-dir "${HERMES_HOME}/newsletter/messages"
                                      :state-file "${HERMES_HOME}/newsletter/campaigns.edn"} nil)
        config-file (str directory "/config.edn")]
    (testing "HERMES_HOME wins when it is set"
      (is (= "/srv/hermes/newsletter/messages"
             (messages-dir-in-environment config-file {"HERMES_HOME" "/srv/hermes" "HOME" "/home/user"}))))
    (testing "without HERMES_HOME the placeholder falls back to .hermes under HOME"
      (is (= "/home/user/.hermes/newsletter/messages"
             (messages-dir-in-environment config-file {"HOME" "/home/user"}))))))

(deftest a-scan-uses-the-requested-instant-or-the-clock-test
  (let [directory (workspace/workspace! "newsletter-scan-instant")
        config-file (str directory "/config.edn")
        messages-directory (str directory "/messages")
        state-file (str directory "/campaigns.edn")
        scanned-at! (fn [options sent-at]
                      (store/write-messages! messages-directory
                                             [{:message-id "one" :sent-at sent-at :subject "News"
                                               :from {:name "Example" :email "news@example.com"}
                                               :headers {"list-unsubscribe" "<https://example.com/leave>"}}])
                      (store/save-state! state-file {})
                      (with-out-str (cli/main! (merge {:command :scan :config config-file} options)))
                      (get-in (store/read-state! state-file) [:pending :weekly :report-id]))
        before (Instant/now)]
    (spit config-file (pr-str {:locale-files [] :minimum-messages-per-window 1
                               :messages-dir messages-directory :state-file state-file}))
    (is (= "2026-12-14T12:00:00Z"
           (scanned-at! {:at "2026-12-14T12:00:00Z"} "2026-12-12T12:00:00Z")))
    (let [scanned-at (Instant/parse (scanned-at! {} (str (.minusSeconds before 60))))]
      (is (not (.isBefore scanned-at before)))
      (is (not (.isAfter scanned-at (Instant/now)))))))

(defn- scanner!
  "A workspace with its state file and functions to stage, scan and deliver there."
  []
  (let [directory (workspace/workspace! "newsletter-scan")
        config-file (str directory "/config.edn")
        messages-directory (str directory "/messages")
        run! (fn [command options]
               (with-out-str (cli/main! (merge {:command command :config config-file} options))))]
    (spit config-file (pr-str {:locale-files [] :minimum-messages-per-window 1
                               :messages-dir messages-directory :state-file (str directory "/campaigns.edn")}))
    {:run! run!
     :scan! (fn [at & messages]
              (store/write-messages! messages-directory messages)
              (edn/read-string (run! :scan {:at at})))}))

(defn- header-only-message
  "A message from one sender whose only unsubscribe evidence is the given headers."
  [email headers]
  {:message-id (str "message-of-" email) :sent-at "2026-12-12T12:00:00Z" :subject "News"
   :from {:name "Example" :email email} :headers headers :body "Our weekly update"})

(deftest a-newsletter-known-only-by-its-header-is-reported-with-its-link-test
  (let [{:keys [run! scan!]} (scanner!)]
    (scan! "2026-12-14T12:00:00Z"
           (header-only-message "news@example.com" {"list-unsubscribe" "<https://example.com/leave>"}))
    (is (str/includes? (run! :deliver {}) "  - 2026-12-12T12:00:00Z | News | https://example.com/leave\n"))))

(deftest one-oddly-shaped-message-does-not-stop-the-scan-test
  (let [{:keys [run! scan!]} (scanner!)
        good (header-only-message "news@example.com" {"list-unsubscribe" "<https://example.com/leave>"})]
    (is (= {:messages-read 8 :campaigns 2 :pending 1 :waiting 0}
           (scan! "2026-12-14T12:00:00Z"
                  (header-only-message "pairs@example.com" [["list-unsubscribe" "<https://example.com/pairs>"]])
                  (header-only-message "text@example.com" "list-unsubscribe")
                  (header-only-message "blank@example.com" {"list-unsubscribe" " "})
                  (header-only-message "list@example.com" {"list-unsubscribe" ["<https://example.com/list>"]})
                  ["not a message"]
                  (assoc good :message-id "odd-text" :subject 7 :body ["News"] :from nil)
                  (assoc good :message-id "text-sender" :from "news@example.com")
                  good)))
    (is (= ["https://example.com/list" "https://example.com/leave"]
           (re-seq #"https://\S+" (run! :deliver {}))))))

(deftest newsletters-found-while-a-report-is-pending-reach-the-next-report-test
  (let [{:keys [run! scan!]} (scanner!)
        link {"list-unsubscribe" "<https://example.com/leave>"}]
    (scan! "2026-12-14T12:00:00Z" (header-only-message "first@example.com" link))
    (is (= {:messages-read 1 :campaigns 1 :pending 1 :waiting 1}
           (scan! "2026-12-15T12:00:00Z" (header-only-message "second@example.com" link))))
    (is (str/includes? (run! :deliver {}) "Found since this report: newsletters from 1 sender."))
    (run! :ack {:report-id "2026-12-14T12:00:00Z"})
    (is (= {:messages-read 0 :campaigns 0 :pending 1 :waiting 0} (scan! "2026-12-21T12:00:00Z")))
    (is (str/includes? (run! :deliver {}) "1. Example <second@example.com> (1 emails)"))))
