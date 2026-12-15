(ns unanswered-email-follow-up.command-flow-test
  (:require [clojure.string :as str]
            [unanswered-email-follow-up.plugin.cli :as cli]
            [unanswered-email-follow-up.plugin.follow-up-store :as store]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- temporary-directory!
  "Create an isolated integration workspace outside the skill tree."
  []
  (str (Files/createTempDirectory "unanswered-email-follow-up-integration" (make-array FileAttribute 0))))

(defflow provider-scan-report-and-acknowledgement-flow
  (let [workspace (temporary-directory!)
        messages-directory (str workspace "/messages")
        state-file (str workspace "/follow-ups.edn")
        providers-file (str workspace "/providers.edn")
        config-file (str workspace "/config.edn")
        project-directory (System/getProperty "user.dir")
        settings {:schedule {:timezone "America/Sao_Paulo" :weekdays [:monday :thursday] :times ["08:00"]}
                  :unanswered-after-days 7
                  :locale-files [(str project-directory "/src/unanswered_email_follow_up/en_us.edn")
                                 (str project-directory "/src/unanswered_email_follow_up/pt_br.edn")]
                  :messages-dir messages-directory
                  :state-file state-file}
        provider-config {:own-addresses ["owner@example.com"]
                         :providers [{:id :command-test
                                      :type :command
                                      :mailbox "All Mail"
                                      :search-command ["bb" "-e"
                                                       (str "(println (slurp \"" project-directory
                                                            "/test/fixtures/command-search.json\"))")]
                                      :read-command ["bb" "-e"
                                                     (str "(println (slurp (str \"" project-directory
                                                          "/test/fixtures/command-message-\""
                                                          "(first *command-line-args*) \".json\")))")
                                                     "{message-id}"]}]}]
    (spit providers-file (pr-str provider-config))
    (spit config-file (pr-str settings))
    (flow/flow "a synthetic provider completes the follow-up reporting cycle"
               (flow/invoke #(cli/main! {:command :fetch :config config-file :providers providers-file}))
               (flow/invoke #(cli/main! {:command :scan :config config-file :at "2026-12-14T08:00:00Z"}))
               (match? 1 (count (get-in (store/read-state! state-file) [:pending :follow-up :candidates])))
               (match? 0 (count (.list (java.io.File. messages-directory))))
               [report-output (flow/invoke #(with-out-str
                                              (cli/main! {:command :deliver :config config-file})))]
               (match? true (every? #(str/includes? report-output %)
                                    ["Report question" "I see your point, thank you." "reply-suggestion"]))
               (match? false (str/includes? report-output "friend@example.com"))
               (match? false (str/includes? report-output "owner@example.com"))
               (match? false (str/includes? report-output "latest-message"))
               (match? 1 (count (:pending (store/read-state! state-file))))
               (flow/invoke #(cli/main! {:command :ack :config config-file
                                         :report-id "2026-12-14T08:00:00Z"
                                         :at "2026-12-14T08:05:00Z"}))
               (match? 0 (count (:pending (store/read-state! state-file))))
               (flow/invoke
                #(spit providers-file
                       (pr-str (assoc-in provider-config [:providers 0 :search-command]
                                         ["bb" "-e" "(println \"[]\")"]))))
               (flow/invoke #(cli/main! {:command :fetch :config config-file :providers providers-file}))
               (flow/invoke #(cli/main! {:command :scan :config config-file :at "2026-12-15T08:00:00Z"}))
               (match? 0 (count (:pending (store/read-state! state-file))))
               [empty-output (flow/invoke #(with-out-str
                                             (cli/main! {:command :deliver :config config-file})))]
               (match? "" empty-output))))
