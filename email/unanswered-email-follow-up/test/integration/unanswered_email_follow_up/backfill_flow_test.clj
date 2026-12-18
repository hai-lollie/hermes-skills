(ns unanswered-email-follow-up.backfill-flow-test
  (:require [clojure.data.json :as json]
            [clojure.test :refer [use-fixtures]]
            [unanswered-email-follow-up.mail-fixture :as fixture]
            [unanswered-email-follow-up.plugin.cli :as cli]
            [unanswered-email-follow-up.plugin.follow-up-store :as store]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]]))

(use-fixtures :each fixture/delete-workspaces)

(defflow backfill-chunks-resume-and-complete-history-flow
  (let [workspace (fixture/workspace! "unanswered-email-backfill-integration")
        messages-directory (str workspace "/messages")
        state-file (str workspace "/follow-ups.edn")
        backfill-file (str workspace "/.cache/backfill-cursors.edn")
        config-file (str workspace "/config.edn")
        project-directory (System/getProperty "user.dir")
        cursor-key [:command-test "All Mail"]
        settings {:unanswered-after-days 7
                  :locale-files [(str project-directory "/src/unanswered_email_follow_up/en_us.edn")
                                 (str project-directory "/src/unanswered_email_follow_up/pt_br.edn")]
                  :messages-dir messages-directory
                  :state-file state-file
                  :backfill-file backfill-file
                  :backfill-chunk-size 2}
        envelope (fn [id]
                   {:id id :messageId (str "<" id "@example.invalid>")
                    :threadId (str "thread-" id) :date "2026-12-01T12:00:00Z"})
        pages {1 {:envelopes [(envelope "one") (envelope "two")] :nextPage "2"}
               2 {:envelopes [(envelope "three") (envelope "four")] :nextPage "3"}
               3 {:envelopes [(envelope "five")]}}
        message (fn [id]
                  {:id id :messageId (str "<" id "@example.invalid>")
                   :threadId (str "thread-" id) :date "2026-12-01T12:00:00Z"
                   :subject (str "Question " id)
                   :from {:name "Friend" :email "friend@example.invalid"}
                   :to [{:name "Owner" :email "owner@example.invalid"}]
                   :body "Could you answer this question?"})]
    (doseq [[page payload] pages]
      (spit (str workspace "/page-" page ".json") (json/write-str payload)))
    (doseq [id ["one" "two" "three" "four" "five"]]
      (spit (str workspace "/message-" id ".json") (json/write-str (message id))))
    (spit config-file (pr-str settings))
    (fixture/configure-mail! config-file
          {:own-addresses ["owner@example.invalid"]
                   :providers [{:id :command-test
                                :type :command
                                :mailbox "All Mail"
                                :timeout-ms 1000
                                :search-command ["bb" "-e"
                                                 (str "(println (slurp (str " (pr-str (str workspace "/page-"))
                                                      " (first *command-line-args*) \".json\")))")
                                                 "{page}"]
                                :read-command ["bb" "-e"
                                               (str "(println (slurp (str " (pr-str (str workspace "/message-"))
                                                    " (first *command-line-args*) \".json\")))")
                                               "{message-id}"]}]})
    (flow/flow "bounded chunks checkpoint RFC anchors and scan all staged history"
               (flow/invoke #(cli/main! {:command :fetch :config config-file
                                         :at "2026-12-14T08:00:00Z"}))
               (match? {:processed-count 2 :complete? false :last-message-id "<two@example.invalid>"}
                       (select-keys (get-in (store/read-state! backfill-file) [:cursors cursor-key])
                                    [:processed-count :complete? :last-message-id]))
               (match? {:complete? false :errors []
                        :backfill [{:provider :command-test :processed-count 2 :complete? false}]}
                       (select-keys (:coverage (store/read-state! state-file)) [:complete? :errors :backfill]))
               (flow/invoke #(cli/main! {:command :scan :config config-file
                                         :at "2026-12-14T08:00:30Z"}))
               [partial-report (flow/invoke #(get-in (store/read-state! state-file) [:pending :follow-up]))
                pending-output (flow/invoke #(with-out-str (cli/main! {:command :pending :config config-file})))]
               (match? {:partial-history? true
                        :candidates [{:subject "Question one"} {:subject "Question two"}]
                        :coverage {:complete? false
                                   :backfill [{:provider :command-test :processed-count 2 :complete? false}]}}
                       partial-report)
               (match? {:follow-up {:partial-history? true
                                    :coverage {:complete? false
                                               :backfill [{:provider :command-test :processed-count 2
                                                           :complete? false}]}}}
                       (read-string pending-output))
               (match? false (get-in (store/read-state! state-file) [:coverage :consumed?]))
               (match? 2 (count (store/read-messages!
                                 (str messages-directory "/"
                                      (:collection-id (store/read-state! backfill-file))))))
               (flow/invoke #(cli/main! {:command :backfill :config config-file
                                         :at "2026-12-14T08:01:00Z"}))
               (match? {:processed-count 4 :complete? false :last-message-id "<four@example.invalid>"}
                       (select-keys (get-in (store/read-state! backfill-file) [:cursors cursor-key])
                                    [:processed-count :complete? :last-message-id]))
               (flow/invoke #(cli/main! {:command :backfill :config config-file
                                         :at "2026-12-14T08:02:00Z"}))
               (match? {:phase :incremental :processed-count 5 :complete? true
                        :last-message-id "<five@example.invalid>"}
                       (select-keys (get-in (store/read-state! backfill-file) [:cursors cursor-key])
                                    [:phase :processed-count :complete? :last-message-id]))
               (match? true (:complete? (:coverage (store/read-state! state-file))))
               (flow/invoke #(cli/main! {:command :scan :config config-file
                                         :at "2026-12-14T08:03:00Z"}))
               (match? 5 (count (get-in (store/read-state! state-file)
                                        [:pending :follow-up :candidates])))
               (flow/invoke #(spit (str workspace "/page-1.json")
                                   (json/write-str {:envelopes [(envelope "six")]})))
               (flow/invoke #(spit (str workspace "/message-six.json")
                                   (json/write-str (message "six"))))
               (flow/invoke #(cli/main! {:command :fetch :config config-file
                                         :at "2026-12-14T08:04:00Z"}))
               (match? "<six@example.invalid>"
                       (get-in (store/read-state! backfill-file)
                               [:cursors cursor-key :incremental-last-message-id]))
               (match? (:collection-id (store/read-state! backfill-file))
                       (get-in (store/read-state! state-file) [:coverage :collection-id]))
               (flow/invoke #(cli/main! {:command :scan :config config-file
                                         :at "2026-12-14T08:05:00Z"}))
               (match? 6 (count (get-in (store/read-state! state-file)
                                        [:pending :follow-up :candidates])))
               (match? 6 (count (store/read-messages!
                                 (str messages-directory "/" (:collection-id (store/read-state! backfill-file))))))
               [status-output (flow/invoke #(with-out-str
                                              (cli/main! {:command :backfill-status :config config-file})))]
               (match? false (boolean (re-find #"example\.invalid" status-output))))))
