(ns unanswered-email-follow-up.coverage-flow-test
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]]
            [unanswered-email-follow-up.plugin.cli :as cli]
            [unanswered-email-follow-up.plugin.follow-up-store :as store])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defflow provider-failure-remains-visible-through-delivery-flow
  (let [workspace (str (Files/createTempDirectory "follow-up-coverage-test" (make-array FileAttribute 0)))
        messages-directory (str workspace "/messages")
        state-file (str workspace "/follow-ups.edn")
        providers-file (str workspace "/providers.edn")
        config-file (str workspace "/config.edn")
        project-directory (System/getProperty "user.dir")
        settings {:locale-files [(str project-directory "/src/unanswered_email_follow_up/en_us.edn")
                                 (str project-directory "/src/unanswered_email_follow_up/pt_br.edn")]
                  :messages-dir messages-directory
                  :state-file state-file}
        payload (json/write-str {:id "good"
                                 :date "2026-12-01T12:00:00Z"
                                 :subject "Report question"
                                 :from {:email "friend@example.com"}
                                 :to [{:email "owner@example.com"}]
                                 :text "Could you send the report?"})
        read-code (str "(if (= \"bad\" (first *command-line-args*)) "
                       "(throw (ex-info \"read failed\" {})) "
                       "(println " (pr-str payload) "))")
        providers {:own-addresses ["owner@example.com"]
                   :providers [{:id :command-test
                                :type :command
                                :mailbox "All Mail"
                                :search-command ["bb" "-e" "(println \"[{\\\"id\\\":\\\"good\\\"},{\\\"id\\\":\\\"bad\\\"}]\")"]
                                :read-command ["bb" "-e" read-code "{message-id}"]}]}]
    (spit config-file (pr-str settings))
    (spit providers-file (pr-str providers))
    (flow/flow "a partial provider read is explicit in the delivered report"
               (flow/invoke #(cli/main! {:command :fetch :config config-file :providers providers-file}))
               (match? false (get-in (store/read-state! state-file) [:coverage :complete?]))
               (flow/invoke #(cli/main! {:command :scan :config config-file :at "2026-12-14T08:00:00Z"}))
               (match? false (get-in (store/read-state! state-file) [:pending :follow-up :coverage :complete?]))
               [report-output (flow/invoke #(with-out-str
                                              (cli/main! {:command :deliver :config config-file})))]
               (match? true (every? #(str/includes? report-output %) ["coverage" "Mail provider command failed" "command-test"]))
               (match? false (str/includes? report-output "friend@example.com"))
               (match? false (str/includes? report-output "owner@example.com")))))
