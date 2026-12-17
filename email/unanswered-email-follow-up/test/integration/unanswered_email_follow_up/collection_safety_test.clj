(ns unanswered-email-follow-up.collection-safety-test
  (:require [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]]
            [clojure.test :refer [use-fixtures]]
            [unanswered-email-follow-up.mail-fixture :as fixture]
            [unanswered-email-follow-up.plugin.cli :as cli]
            [unanswered-email-follow-up.plugin.follow-up-store :as store]))

(use-fixtures :each fixture/delete-workspaces)

(defn- workspace!
  "Create an isolated collection-safety workspace."
  []
  (fixture/workspace! "follow-up-collection-safety"))

(defn- write-configuration!
  "Write private test configuration and one command provider."
  [workspace search-payload read-payload]
  (let [project-directory (System/getProperty "user.dir")
        config-file (str workspace "/config.edn")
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
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"] :providers [provider]})
    {:config config-file}))

(defflow cache-write-failure-leaves-incomplete-coverage-flow
  (let [workspace (workspace!)
        {:keys [config]} (write-configuration! workspace "[{\"id\":\"one\"}]"
                                                         "{\"id\":\"one\",\"from\":{\"email\":\"friend@example.invalid\"}}")
        state-file (str workspace "/follow-ups.edn")]
    (flow/flow "a cache replacement failure cannot leave stale complete coverage"
               (flow/invoke #(cli/main! {:command :fetch :config config}))
               (match? true (get-in (store/read-state! state-file) [:coverage :complete?]))
               [write-result (flow/invoke
                              #(with-redefs [store/write-messages! (fn [& _]
                                                                     (throw (java.io.IOException. "cache write failed")))]
                                 (try
                                   (cli/main! {:command :fetch :config config})
                                   (catch java.io.IOException _ ::expected))))]
               (match? ::expected write-result)
               (match? false (get-in (store/read-state! state-file) [:coverage :complete?]))
               (match? true (string? (get-in (store/read-state! state-file) [:coverage :collection-id]))))))

(defflow consumed-collection-preserves-report-until-a-fresh-empty-fetch-flow
  (let [workspace (workspace!)
        message "{\"id\":\"one\",\"date\":\"2026-12-01T12:00:00Z\",\"subject\":\"Report question\",\"from\":{\"email\":\"friend@example.invalid\"},\"text\":\"Could you send the report?\"}"
        {:keys [config]} (write-configuration! workspace "[{\"id\":\"one\"}]" message)
        state-file (str workspace "/follow-ups.edn")]
    (flow/flow "a consumed collection cannot silently clear an unacknowledged report"
               (flow/invoke #(cli/main! {:command :fetch :config config}))
               (flow/invoke #(cli/main! {:command :scan :config config :at "2026-12-14T08:00:00Z"}))
               (match? 1 (count (get-in (store/read-state! state-file) [:pending :follow-up :candidates])))
               (flow/invoke #(cli/main! {:command :scan :config config :at "2026-12-15T08:00:00Z"}))
               (match? 1 (count (get-in (store/read-state! state-file) [:pending :follow-up :candidates])))
               (match? false (get-in (store/read-state! state-file) [:coverage :complete?]))
               (flow/invoke #(fixture/configure-mail! config
                                                      {:own-addresses ["owner@example.invalid"]
                                                       :providers [{:id :command-test :type :command :mailbox "All Mail"
                                                                    :search-command ["bb" "-e" "(println \"[]\")"]
                                                                    :read-command ["bb" "-e" "(println \"null\")"]}]}))
               (flow/invoke #(cli/main! {:command :fetch :config config}))
               (flow/invoke #(cli/main! {:command :scan :config config :at "2026-12-16T08:00:00Z"}))
               (match? 0 (count (:pending (store/read-state! state-file)))))))

(defn- staged-pages
  "A staged MCP file body listing synthetic messages on one search page."
  [messages]
  {:pages [{:envelopes (mapv #(select-keys % [:id :messageId]) messages)}]
   :reads messages})

(defflow generation-scoped-mcp-staging-rejects-stale-files-flow
  (let [workspace (workspace!)
        {:keys [config]} (write-configuration! workspace "[]" "null")
        state-file (str workspace "/follow-ups.edn")
        message-file (str workspace "/mcp-message.json")
        stale-file (str workspace "/stale-message.json")
        message {:id "incoming"
                 :messageId "<incoming@example.invalid>"
                 :date "2026-12-01T12:00:00Z"
                 :subject "Report question"
                 :from {:email "friend@example.invalid"}
                 :text "Could you send the report?"}]
    (fixture/staged-file! message-file (staged-pages [message]))
    (fixture/staged-file! stale-file (staged-pages [message]))
    (flow/flow "stale MCP files cannot contaminate a newer collection"
               (flow/invoke #(fixture/configure-mail! config
                                                      {:own-addresses ["owner@example.invalid"]
                                                       :providers [{:id :gmail :type :mcp :mailbox "All Mail"}]}))
               (flow/invoke #(cli/main! {:command :fetch :config config}))
               [first-id (flow/invoke #(get-in (store/read-state! state-file) [:coverage :collection-id]))]
               (flow/invoke #(cli/main! {:command :fetch :config config}))
               [current-id (flow/invoke #(get-in (store/read-state! state-file) [:coverage :collection-id]))]
               (match? [:gmail] (get-in (store/read-state! state-file) [:coverage :pending-providers]))
               [stale-result (flow/invoke #(try
                                             (cli/main! {:command :stage :config config :collection-id first-id
                                                         :provider-id :gmail
                                                         :staged-file stale-file})
                                             (catch clojure.lang.ExceptionInfo _ ::stale)))]
               (match? ::stale stale-result)
               (match? false (.exists (java.io.File. stale-file)))
               (flow/invoke #(cli/main! {:command :stage :config config :collection-id current-id
                                         :provider-id :gmail
                                         :staged-file message-file}))
               (match? {:complete? true :pending-providers [] :errors []}
                       (get-in (store/read-state! state-file) [:coverage]))
               (flow/invoke #(cli/main! {:command :scan :config config :at "2026-12-14T08:00:00Z"}))
               (match? 1 (count (get-in (store/read-state! state-file) [:pending :follow-up :candidates])))
               (match? false (.exists (java.io.File. (str workspace "/messages") current-id)))
               (match? false (.exists (java.io.File. message-file))))))

(defflow stage-appends-providers-and-refuses-unassigned-ones-flow
  (let [workspace (workspace!)
        {:keys [config]} (write-configuration! workspace "[]" "null")
        state-file (str workspace "/follow-ups.edn")
        gmail-file (str workspace "/gmail.json")
        proton-file (str workspace "/proton.json")
        gmail {:id "1" :messageId "gmail" :date "2026-12-01T12:00:00Z" :from {:email "friend@example.invalid"}}
        proton {:id "1" :messageId "proton" :date "2026-12-01T12:00:00Z" :from {:email "friend@example.invalid"}}]
    (flow/flow "provider appends preserve earlier messages; a provider no longer pending is refused"
               (flow/invoke #(fixture/configure-mail! config
                                                      {:own-addresses ["owner@example.invalid"]
                                                       :providers [{:id :gmail :type :mcp :mailbox "All Mail"}
                                                                   {:id :proton :type :mcp :mailbox "Archive"}]}))
               (flow/invoke #(cli/main! {:command :fetch :config config}))
               [collection-id (flow/invoke #(get-in (store/read-state! state-file) [:coverage :collection-id]))]
               (flow/invoke #(fixture/staged-file! gmail-file (staged-pages [gmail])))
               (flow/invoke #(cli/main! {:command :stage :config config :provider-id :gmail
                                         :collection-id collection-id :staged-file gmail-file}))
               (match? {:complete? false :pending-providers [:proton]}
                       (get-in (store/read-state! state-file) [:coverage]))
               (flow/invoke #(fixture/staged-file! proton-file (staged-pages [proton])))
               (flow/invoke #(cli/main! {:command :stage :config config :provider-id :proton
                                         :collection-id collection-id :staged-file proton-file}))
               [coverage (flow/invoke #(get-in (store/read-state! state-file) [:coverage]))]
               (match? {:complete? true :pending-providers []} coverage)
               (flow/invoke #(fixture/staged-file! gmail-file (staged-pages [(assoc gmail :messageId "late")])))
               [refusal (flow/invoke #(try
                                        (cli/main! {:command :stage :config config :provider-id :gmail
                                                    :collection-id collection-id :staged-file gmail-file})
                                        ::staged
                                        (catch clojure.lang.ExceptionInfo failure (ex-message failure))))]
               (match? "Provider is not pending coverage acknowledgement" refusal)
               (match? false (.exists (java.io.File. gmail-file)))
               (match? coverage (flow/invoke #(get-in (store/read-state! state-file) [:coverage])))
               (match? ["gmail" "proton"]
                       (mapv :message-id
                             (store/read-messages! (java.io.File. (str workspace "/messages") collection-id)))))))

(defflow inactive-generation-is-reclaimed-on-next-fetch-flow
  (let [workspace (workspace!)
        {:keys [config]} (write-configuration! workspace "[]" "null")
        state-file (str workspace "/follow-ups.edn")]
    (flow/flow "a new fetch reclaims the previous generation directory"
               (flow/invoke #(cli/main! {:command :fetch :config config}))
               [first-id (flow/invoke #(get-in (store/read-state! state-file) [:coverage :collection-id]))]
               (flow/invoke #(cli/main! {:command :fetch :config config}))
               (match? false (.exists (java.io.File. (str workspace "/messages") first-id))))))

(defflow consumed-cleanup-is-retried-by-later-scan-flow
  (let [workspace (workspace!)
        {:keys [config]} (write-configuration! workspace "[]" "null")
        state-file (str workspace "/follow-ups.edn")
        attempts (atom 0)
        original-delete store/delete-collection!]
    (flow/flow "a consumed generation is retried after its first cleanup fails"
               (flow/invoke #(cli/main! {:command :fetch :config config}))
               [collection-id (flow/invoke #(get-in (store/read-state! state-file) [:coverage :collection-id]))]
               [first-result (flow/invoke #(with-redefs [store/delete-collection!
                                                         (fn [& args]
                                                           (swap! attempts inc)
                                                           (if (= 1 @attempts)
                                                             (throw (java.io.IOException. "cleanup failed"))
                                                             (apply original-delete args)))]
                                             (try
                                               (cli/main! {:command :scan :config config :at "2026-12-14T08:00:00Z"})
                                               (catch java.io.IOException _ ::failed))))]
               (match? ::failed first-result)
               (flow/invoke #(with-redefs [store/delete-collection!
                                           (fn [& args]
                                             (swap! attempts inc)
                                             (apply original-delete args))]
                               (cli/main! {:command :scan :config config :at "2026-12-15T08:00:00Z"})))
               (match? 2 @attempts)
               (match? false (.exists (java.io.File. (str workspace "/messages") collection-id))))))
