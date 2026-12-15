(ns unanswered-email-follow-up.collection-safety-test
  (:require [clojure.data.json :as json]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]]
            [unanswered-email-follow-up.plugin.cli :as cli]
            [unanswered-email-follow-up.plugin.follow-up-store :as store])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- workspace!
  "Create an isolated collection-safety workspace."
  []
  (str (Files/createTempDirectory "follow-up-collection-safety" (make-array FileAttribute 0))))

(defn- write-configuration!
  "Write private test configuration and one command provider."
  [workspace search-payload read-payload]
  (let [project-directory (System/getProperty "user.dir")
        config-file (str workspace "/config.edn")
        providers-file (str workspace "/providers.edn")
        settings {:locale-files [(str project-directory "/src/unanswered_email_follow_up/en_us.edn")
                                 (str project-directory "/src/unanswered_email_follow_up/pt_br.edn")]
                  :messages-dir (str workspace "/messages")
                  :state-file (str workspace "/follow-ups.edn")}
        provider {:id :command-test
                  :type :command
                  :mailbox "All Mail"
                  :search-command ["bb" "-e" (str "(println " (pr-str search-payload) ")")]
                  :read-command ["bb" "-e" (str "(println " (pr-str read-payload) ")")]}]
    (spit config-file (pr-str settings))
    (spit providers-file (pr-str {:own-addresses ["owner@example.com"] :providers [provider]}))
    {:config config-file :providers providers-file}))

(defflow cache-write-failure-leaves-incomplete-coverage-flow
  (let [workspace (workspace!)
        {:keys [config providers]} (write-configuration! workspace "[{\"id\":\"one\"}]"
                                                         "{\"id\":\"one\",\"from\":{\"email\":\"friend@example.com\"}}")
        state-file (str workspace "/follow-ups.edn")]
    (flow/flow "a cache replacement failure cannot leave stale complete coverage"
               (flow/invoke #(cli/main! {:command :fetch :config config :providers providers}))
               (match? true (get-in (store/read-state! state-file) [:coverage :complete?]))
               [write-result (flow/invoke
                              #(with-redefs [store/write-messages! (fn [& _]
                                                                     (throw (java.io.IOException. "cache write failed")))]
                                 (try
                                   (cli/main! {:command :fetch :config config :providers providers})
                                   (catch java.io.IOException _ ::expected))))]
               (match? ::expected write-result)
               (match? false (get-in (store/read-state! state-file) [:coverage :complete?]))
               (match? true (string? (get-in (store/read-state! state-file) [:coverage :collection-id]))))))

(defflow consumed-collection-preserves-report-until-a-fresh-empty-fetch-flow
  (let [workspace (workspace!)
        message "{\"id\":\"one\",\"date\":\"2026-12-01T12:00:00Z\",\"subject\":\"Report question\",\"from\":{\"email\":\"friend@example.com\"},\"text\":\"Could you send the report?\"}"
        {:keys [config providers]} (write-configuration! workspace "[{\"id\":\"one\"}]" message)
        state-file (str workspace "/follow-ups.edn")]
    (flow/flow "a consumed collection cannot silently clear an unacknowledged report"
               (flow/invoke #(cli/main! {:command :fetch :config config :providers providers}))
               (flow/invoke #(cli/main! {:command :scan :config config :at "2026-12-14T08:00:00Z"}))
               (match? 1 (count (get-in (store/read-state! state-file) [:pending :follow-up :candidates])))
               (flow/invoke #(cli/main! {:command :scan :config config :at "2026-12-15T08:00:00Z"}))
               (match? 1 (count (get-in (store/read-state! state-file) [:pending :follow-up :candidates])))
               (match? false (get-in (store/read-state! state-file) [:coverage :complete?]))
               (flow/invoke #(spit providers (pr-str {:own-addresses ["owner@example.com"]
                                                      :providers [{:id :command-test :type :command :mailbox "All Mail"
                                                                   :search-command ["bb" "-e" "(println \"[]\")"]
                                                                   :read-command ["bb" "-e" "(println \"null\")"]}]})))
               (flow/invoke #(cli/main! {:command :fetch :config config :providers providers}))
               (flow/invoke #(cli/main! {:command :scan :config config :at "2026-12-16T08:00:00Z"}))
               (match? 0 (count (:pending (store/read-state! state-file)))))))

(defflow generation-scoped-mcp-staging-rejects-stale-files-flow
  (let [workspace (workspace!)
        {:keys [config providers]} (write-configuration! workspace "[]" "null")
        state-file (str workspace "/follow-ups.edn")
        message-file (str workspace "/mcp-message.json")
        message {:id "incoming"
                 :date "2026-12-01T12:00:00Z"
                 :subject "Report question"
                 :from {:email "friend@example.com"}
                 :text "Could you send the report?"}]
    (spit message-file (json/write-str [message]))
    (flow/flow "stale MCP files cannot contaminate a newer collection"
               (flow/invoke #(spit providers
                                   (pr-str {:own-addresses ["owner@example.com"]
                                            :providers [{:id :gmail :type :mcp :mailbox "All Mail"}]})))
               (flow/invoke #(cli/main! {:command :fetch :config config :providers providers}))
               [first-id (flow/invoke #(get-in (store/read-state! state-file) [:coverage :collection-id]))]
               (flow/invoke #(cli/main! {:command :fetch :config config :providers providers}))
               [current-id (flow/invoke #(get-in (store/read-state! state-file) [:coverage :collection-id]))]
               [stale-result (flow/invoke #(try
                                             (cli/main! {:command :stage :config config :collection-id first-id
                                                         :provider-id :gmail
                                                         :messages-file message-file})
                                             (catch clojure.lang.ExceptionInfo _ ::stale)))]
               (match? ::stale stale-result)
               (flow/invoke #(cli/main! {:command :stage :config config :collection-id current-id
                                         :provider-id :gmail
                                         :messages-file message-file}))
               (flow/invoke #(cli/main! {:command :record-coverage :config config :provider-id :gmail
                                         :collection-id current-id :errors []}))
               (flow/invoke #(cli/main! {:command :scan :config config :at "2026-12-14T08:00:00Z"}))
               (match? 1 (count (get-in (store/read-state! state-file) [:pending :follow-up :candidates])))
               (match? false (.exists (java.io.File. (str workspace "/messages") current-id))))))
