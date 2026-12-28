(ns unanswered-email-follow-up.cli-test
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is use-fixtures]]
            [unanswered-email-follow-up.logic.backfill :as backfill]
            [unanswered-email-follow-up.logic.mail :as mail]
            [unanswered-email-follow-up.logic.report :as report]
            [unanswered-email-follow-up.mail-fixture :as fixture]
            [unanswered-email-follow-up.plugin.cli :as cli]
            [unanswered-email-follow-up.plugin.follow-up-store :as store]))

(use-fixtures :each fixture/delete-workspaces)

(deftest empty-own-addresses-fails-closed-before-fetch-test
  (let [workspace (fixture/workspace! "follow-up-cli-test")
        config-file (str workspace "/config.edn")
        settings {:locale-files []
                  :messages-dir (str workspace "/messages")
                  :state-file (str workspace "/follow-ups.edn")}]
    (spit config-file (pr-str settings))
    (fixture/configure-mail! config-file {:own-addresses [] :providers []})
    (is (thrown? clojure.lang.ExceptionInfo
                 (cli/main! {:command :fetch :config config-file})))))

(deftest whitespace-own-addresses-fail-closed-before-fetch-test
  (let [workspace (fixture/workspace! "follow-up-cli-blank-owner-test")
        config-file (str workspace "/config.edn")
        settings {:locale-files []
                  :messages-dir (str workspace "/messages")
                  :state-file (str workspace "/follow-ups.edn")}]
    (spit config-file (pr-str settings))
    (fixture/configure-mail! config-file {:own-addresses ["   "] :providers []})
    (is (thrown? clojure.lang.ExceptionInfo
                 (cli/main! {:command :fetch :config config-file})))))

(deftest empty-providers-fail-fetch-and-scan-without-clearing-reports-test
  (doseq [command [:fetch :scan]]
    (let [workspace (fixture/workspace! "follow-up-empty-providers-test")
          config-file (str workspace "/config.edn")
          state-file (str workspace "/follow-ups.edn")
          previous-state {:pending {:follow-up {:report-id "prior-report" :candidates [{:thread-id "prior"}]}}}]
      (spit config-file (pr-str {:locale-files []
                                 :messages-dir (str workspace "/messages")
                                 :state-file state-file
                                 :backfill-file (str workspace "/backfill.edn")}))
      (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"] :providers []})
      (store/save-state! state-file previous-state)
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"at least one provider"
                            (cli/main! {:command command :config config-file}))
          (str command))
      (is (= previous-state (store/read-state! state-file)) (str command)))))

(deftest unknown-provider-types-fail-fetch-and-scan-explicitly-test
  (doseq [command [:fetch :scan]]
    (let [workspace (fixture/workspace! "follow-up-unknown-provider-test")
          config-file (str workspace "/config.edn")
          state-file (str workspace "/follow-ups.edn")
          previous-state {:pending {:follow-up {:report-id "prior-report" :candidates [{:thread-id "prior"}]}}}]
      (spit config-file (pr-str {:locale-files []
                                 :messages-dir (str workspace "/messages")
                                 :state-file state-file
                                 :backfill-file (str workspace "/backfill.edn")}))
      (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                    :providers [{:id :mystery :type :smtp :mailbox "All Mail"}]})
      (store/save-state! state-file previous-state)
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Unknown mail provider type"
                            (cli/main! {:command command :config config-file}))
          (str command))
      (is (= previous-state (store/read-state! state-file)) (str command)))))

(deftest mcp-staging-rejects-command-provider-descriptors-test
  (let [workspace (fixture/workspace! "follow-up-stage-type-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        staged-file (str workspace "/staged.json")]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file state-file}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                  :providers [{:id :command-test :type :command :mailbox "All Mail"
                                               :search-command ["bb" "-e" "(println \"[]\")"]
                                               :read-command ["bb" "-e" "(println \"null\")"]}]})
    (cli/main! {:command :fetch :config config-file})
    (fixture/staged-file! staged-file {:pages [{:envelopes []}] :reads []})
    (is (thrown-with-msg?
         clojure.lang.ExceptionInfo #"MCP staging requires :type :mcp"
         (cli/main! {:command :stage :config config-file
                     :provider-id :command-test
                     :collection-id (get-in (store/read-state! state-file) [:coverage :collection-id])
                     :staged-file staged-file})))
    (is (false? (.exists (java.io.File. staged-file))))))

(deftest duplicate-provider-ids-fail-fetch-and-scan-test
  (doseq [command [:fetch :scan]]
    (let [workspace (fixture/workspace! "follow-up-duplicate-provider-test")
          config-file (str workspace "/config.edn")
          state-file (str workspace "/follow-ups.edn")
          previous-state {:pending {:follow-up {:report-id "prior-report" :candidates []}}}]
      (spit config-file (pr-str {:locale-files []
                                 :messages-dir (str workspace "/messages")
                                 :state-file state-file}))
      (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                    :providers [{:id :same :type :mcp :mailbox "One"}
                                                {:id :same :type :mcp :mailbox "Two"}]})
      (store/save-state! state-file previous-state)
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Duplicate provider ID"
                            (cli/main! {:command command :config config-file}))
          (str command))
      (is (= previous-state (store/read-state! state-file)) (str command)))))

(deftest mcp-provider-requires-explicit-coverage-acknowledgement-test
  (let [workspace (fixture/workspace! "follow-up-mcp-coverage-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        settings {:locale-files []
                  :messages-dir (str workspace "/messages")
                  :state-file state-file}
        provider-config {:own-addresses ["owner@example.com"]
                         :providers [{:id :gmail :type :mcp :mailbox "All Mail"}]}]
    (spit config-file (pr-str settings))
    (fixture/configure-mail! config-file provider-config)
    (cli/main! {:command :fetch :config config-file})
    (is (false? (:complete? (:coverage (store/read-state! state-file)))))
    (is (= [:gmail] (:pending-providers (:coverage (store/read-state! state-file)))))
    (cli/main! {:command :record-coverage :config config-file :provider-id :gmail
                :collection-id (:collection-id (:coverage (store/read-state! state-file)))
                :errors []})
    (is (true? (:complete? (:coverage (store/read-state! state-file)))))
    (is (empty? (:pending-providers (:coverage (store/read-state! state-file)))))
    (cli/main! {:command :fetch :config config-file})
    (cli/main! {:command :record-coverage :config config-file :provider-id :gmail
                :collection-id (:collection-id (:coverage (store/read-state! state-file)))
                :errors [{:error "page cap for recipient@example.com"}]})
    (let [coverage (:coverage (store/read-state! state-file))]
      (is (false? (:complete? coverage)))
      (is (= 1 (count (:errors coverage))))
      (is (not (re-find #"recipient@example.com" (pr-str coverage)))))))

(deftest record-coverage-preserves-fingerprint-for-later-scan-guard-test
  (let [workspace (fixture/workspace! "follow-up-coverage-fingerprint-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        write-provider! (fn [provider-id]
                          (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                                        :providers [{:id provider-id :type :mcp :mailbox "All Mail"}]}))]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file state-file
                               :backfill-file (str workspace "/backfill.edn")}))
    (write-provider! :gmail)
    (cli/main! {:command :fetch :config config-file})
    (let [coverage (:coverage (store/read-state! state-file))
          fingerprint-before (:provider-fingerprint coverage)]
      (is (string? fingerprint-before))
      (cli/main! {:command :record-coverage :config config-file
                  :provider-id :gmail :collection-id (:collection-id coverage) :errors []})
      (is (= fingerprint-before
             (:provider-fingerprint (:coverage (store/read-state! state-file))))))
    (let [scan-output (read-string (with-out-str
                                     (cli/main! {:command :scan :config config-file})))]
      (is (true? (:fresh-collection scan-output))))
    (write-provider! :proton)
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Provider configuration changed"
                          (cli/main! {:command :scan :config config-file})))))

(deftest stale-collection-coverage-is-rejected-test
  (let [workspace (fixture/workspace! "follow-up-generation-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        settings {:locale-files [] :messages-dir (str workspace "/messages") :state-file state-file}
        provider-config {:own-addresses ["owner@example.com"]
                         :providers [{:id :gmail :type :mcp :mailbox "All Mail"}]}]
    (spit config-file (pr-str settings))
    (fixture/configure-mail! config-file provider-config)
    (cli/main! {:command :fetch :config config-file})
    (let [first-id (:collection-id (:coverage (store/read-state! state-file)))]
      (cli/main! {:command :fetch :config config-file})
      (let [current-id (:collection-id (:coverage (store/read-state! state-file)))]
        (is (string? current-id))
        (is (not= first-id current-id))
        (is (thrown? clojure.lang.ExceptionInfo
                     (cli/main! {:command :record-coverage :config config-file :provider-id :gmail
                                 :collection-id first-id :errors []})))
        (cli/main! {:command :record-coverage :config config-file :provider-id :gmail
                    :collection-id current-id :errors []})
        (is (true? (:complete? (:coverage (store/read-state! state-file)))))))))

(deftest mcp-only-providers-retain-legacy-fetch-and-reject-explicit-backfill-test
  (let [workspace (fixture/workspace! "follow-up-mcp-backfill-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        backfill-file (str workspace "/backfill.edn")
        settings {:locale-files []
                  :messages-dir (str workspace "/messages")
                  :state-file state-file
                  :backfill-file backfill-file}]
    (spit config-file (pr-str settings))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                  :providers [{:id :gmail :type :mcp :mailbox "All Mail"}]})
    (cli/main! {:command :fetch :config config-file})
    (is (= [:gmail] (:pending-providers (:coverage (store/read-state! state-file)))))
    (is (false? (:complete? (:coverage (store/read-state! state-file)))))
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"page-capable providers"
                          (cli/main! {:command :backfill :config config-file})))))

(deftest mixed-providers-reject-backfill-and-use-legacy-fetch-test
  (let [workspace (fixture/workspace! "follow-up-mixed-provider-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        backfill-file (str workspace "/backfill.edn")]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file state-file
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                  :providers [{:id :command-test :type :command :mailbox "All Mail"
                                               :search-command ["bb" "-e" "(println \"[]\")"]
                                               :read-command ["bb" "-e" "(println \"null\")"]}
                                              {:id :gmail :type :mcp :mailbox "All Mail"}]})
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"page-capable providers"
                          (cli/main! {:command :backfill :config config-file})))
    (cli/main! {:command :fetch :config config-file})
    (let [coverage (:coverage (store/read-state! state-file))]
      (is (= [:gmail] (:pending-providers coverage)))
      (is (false? (:complete? coverage)))
      (is (not (.exists (java.io.File. backfill-file))))
      (cli/main! {:command :record-coverage :config config-file
                  :provider-id :gmail :collection-id (:collection-id coverage) :errors []})
      (is (true? (:complete? (:coverage (store/read-state! state-file))))))))

(deftest mixed-disposable-fetch-does-not-use-incremental-cursor-test
  (let [workspace (fixture/workspace! "follow-up-mixed-cursor-isolation-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        page-file (str workspace "/page")
        provider-config {:own-addresses ["owner@example.invalid"]
                         :providers [{:id :command-test :type :command :mailbox "All Mail"
                                      :search-command ["bb" "-e"
                                                       (str "(spit " (pr-str page-file)
                                                            " (first *command-line-args*)) (println \"[]\")")
                                                       "{page}"]
                                      :read-command ["bb" "-e" "(println \"null\")"]}
                                     {:id :mcp-test :type :mcp :mailbox "All Mail"}]}]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file provider-config)
    (store/save-state! backfill-file
                       {:collection-id "synthetic-collection"
                        :fingerprint (cli/provider-fingerprint provider-config)
                        :cursors {[:command-test "All Mail"]
                                  (assoc (backfill/initial-cursor)
                                         :complete? true :phase :incremental
                                         :incremental-last-message-id "<anchor@example.invalid>"
                                         :next-page "saved-page" :page-complete? true)}})
    (cli/main! {:command :fetch :config config-file})
    (is (= "1" (slurp page-file)))
    (is (not-any? #(str/includes? (:error %) "Incremental cursor not found")
                  (get-in (store/read-state! (str workspace "/follow-ups.edn")) [:coverage :errors])))))

(deftest backfill-status-uses-opaque-stable-cursor-ids-test
  (let [workspace (fixture/workspace! "follow-up-status-privacy-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        provider-id "owner@example.invalid"
        mailbox "Private owner@example.invalid"]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file}))
    (store/save-state! backfill-file
                       {:cursors {[provider-id mailbox]
                                  (assoc (backfill/initial-cursor)
                                         :last-sent-at "2026-12-01T00:00:00Z"
                                         :updated-at "2026-12-02T00:00:00Z")}})
    (let [first-output (with-out-str
                         (cli/main! {:command :backfill-status :config config-file}))
          second-output (with-out-str
                          (cli/main! {:command :backfill-status :config config-file}))
          cursor-ids (keys (:cursors (read-string first-output)))]
      (is (= first-output second-output))
      (is (= 1 (count cursor-ids)))
      (is (every? #(and (string? %) (re-matches #"[a-f0-9]{64}" %)) cursor-ids))
      (is (not (str/includes? first-output provider-id)))
      (is (not (str/includes? first-output mailbox))))))

(deftest new-command-mailbox-requires-its-own-backfill-test
  (let [workspace (fixture/workspace! "follow-up-new-backfill-provider-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        collection-id "synthetic-collection"
        descriptor (fn [provider-id mailbox]
                     {:id provider-id :type :command :mailbox mailbox
                      :search-command ["bb" "-e" "(println \"[]\")" "{page}"]
                      :read-command ["bb" "-e" "(println \"null\")"]})]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                  :providers [(descriptor :existing "All Mail")
                                              (descriptor :new-provider "Archive")]})
    (store/save-state! backfill-file
                       {:collection-id collection-id
                        :fingerprint (cli/provider-fingerprint (fixture/mail-identity config-file))
                        :cursors {[:existing "All Mail"]
                                  (assoc (backfill/initial-cursor) :complete? true :phase :incremental)}})
    (cli/main! {:command :fetch :config config-file})
    (is (true? (get-in (store/read-state! backfill-file)
                       [:cursors [:new-provider "Archive"] :complete?])))))

(deftest stale-removed-provider-cursor-does-not-force-transient-cleanup-test
  (let [workspace (fixture/workspace! "follow-up-stale-cursor-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        backfill-file (str workspace "/backfill.edn")
        collection-id "synthetic-collection"
        collection-directory (str workspace "/messages/" collection-id)]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file state-file
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                  :providers [{:id :current :type :command :mailbox "All Mail"
                                               :search-command ["bb" "-e" "(println \"[]\")" "{page}"]
                                               :read-command ["bb" "-e" "(println \"null\")"]}]})
    (store/save-state! backfill-file
                       {:collection-id collection-id
                        :fingerprint (cli/provider-fingerprint (fixture/mail-identity config-file))
                        :cursors {[:current "All Mail"]
                                  (assoc (backfill/initial-cursor) :complete? true :phase :incremental)
                                  [:removed "Old Mailbox"]
                                  (backfill/initial-cursor)}})
    (store/write-messages! collection-directory
                           [{:provider :current :mailbox "All Mail" :envelope-id "one"
                             :message-id "<one@example.invalid>" :sent-at "2026-12-01T00:00:00Z"}])
    (store/save-state! state-file
                       {:coverage {:complete? true :errors [] :pending-providers []
                                   :collection-id collection-id :consumed? false}})
    (cli/main! {:command :scan :config config-file})
    (is (false? (get-in (store/read-state! state-file) [:coverage :consumed?])))
    (is (= 1 (count (store/read-messages! collection-directory))))))

(deftest missing-cursor-fingerprint-starts-a-new-isolated-lifecycle-test
  (let [workspace (fixture/workspace! "follow-up-missing-fingerprint-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        cursor-key [:current "All Mail"]]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                  :providers [{:id :current :type :command :mailbox "All Mail"
                                               :search-command ["bb" "-e" "(println \"[]\")" "{page}"]
                                               :read-command ["bb" "-e" "(println \"null\")"]}]})
    (store/save-state! backfill-file
                       {:collection-id "legacy-collection"
                        :cursors {cursor-key (assoc (backfill/initial-cursor)
                                                    :complete? true :phase :incremental)}})
    (cli/main! {:command :backfill :config config-file})
    (let [state (store/read-state! backfill-file)]
      (is (string? (:fingerprint state)))
      (is (not= "legacy-collection" (:collection-id state)))
      (is (zero? (get-in state [:cursors cursor-key :processed-count]))))))

(deftest descriptor-and-query-changes-start-isolated-backfill-generations-test
  (doseq [{:keys [initial-descriptors changed-descriptors initial-terms changed-terms]}
          [{:initial-descriptors [{:id :old :mailbox "Old"} {:id :current :mailbox "Current"}]
            :changed-descriptors [{:id :current :mailbox "Current"}]
            :initial-terms ["-is:draft"] :changed-terms ["-is:draft"]}
           {:initial-descriptors [{:id :current :mailbox "Current"}]
            :changed-descriptors [{:id :current :mailbox "Current"} {:id :added :mailbox "Added"}]
            :initial-terms ["-is:draft"] :changed-terms ["-is:draft"]}
           {:initial-descriptors [{:id :current :mailbox "Current"}]
            :changed-descriptors [{:id :current :mailbox "Renamed"}]
            :initial-terms ["-is:draft"] :changed-terms ["-is:draft"]}
           {:initial-descriptors [{:id :current :mailbox "Current"}]
            :changed-descriptors [{:id :current :mailbox "Current"}]
            :initial-terms ["-is:draft"] :changed-terms []}]]
    (let [workspace (fixture/workspace! "follow-up-fingerprint-test")
          config-file (str workspace "/config.edn")
          backfill-file (str workspace "/backfill.edn")
          state-file (str workspace "/follow-ups.edn")
          descriptor (fn [{:keys [id mailbox]}]
                       {:id id :type :command :mailbox mailbox
                        :search-command ["bb" "-e" "(println \"[]\")" "{page}"]
                        :read-command ["bb" "-e" "(println \"null\")"]})
          write-providers! (fn [descriptors query-terms]
                             (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                                           :query-terms query-terms
                                                           :providers (mapv descriptor descriptors)}))]
      (spit config-file (pr-str {:locale-files []
                                 :messages-dir (str workspace "/messages")
                                 :state-file state-file
                                 :backfill-file backfill-file}))
      (write-providers! initial-descriptors initial-terms)
      (cli/main! {:command :backfill :config config-file})
      (let [old-state (store/read-state! backfill-file)
            old-collection-id (:collection-id old-state)
            old-directory (str workspace "/messages/" old-collection-id)]
        (store/write-messages! old-directory
                               [{:provider :old :mailbox "Old" :envelope-id "old"
                                 :message-id "<same@example.invalid>" :sent-at "2026-12-01T00:00:00Z"}])
        (write-providers! changed-descriptors changed-terms)
        (cli/main! {:command :fetch :config config-file})
        (let [new-state (store/read-state! backfill-file)
              new-directory (str workspace "/messages/" (:collection-id new-state))]
          (is (not= old-collection-id (:collection-id new-state)))
          (is (not= (:fingerprint old-state) (:fingerprint new-state)))
          (is (= (set (map (juxt :id :mailbox) changed-descriptors))
                 (set (keys (:cursors new-state)))))
          (cli/main! {:command :scan :config config-file})
          (is (empty? (store/read-messages! new-directory)))
          (is (= 1 (count (store/read-messages! old-directory)))))))))

(deftest normalized-own-address-changes-control-fingerprint-lifecycle-test
  (let [workspace (fixture/workspace! "follow-up-owner-fingerprint-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        write-providers! (fn [own-addresses]
                           (fixture/configure-mail! config-file {:own-addresses own-addresses
                                                         :providers [{:id :current :type :command :mailbox "All Mail"
                                                                      :search-command ["bb" "-e" "(println \"[]\")" "{page}"]
                                                                      :read-command ["bb" "-e" "(println \"null\")"]}]}))]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file}))
    (write-providers! [" B@example.invalid " "a@example.invalid"])
    (cli/main! {:command :backfill :config config-file})
    (let [original (store/read-state! backfill-file)]
      (write-providers! ["a@example.invalid" "b@example.invalid"])
      (cli/main! {:command :fetch :config config-file})
      (is (= (:collection-id original)
             (:collection-id (store/read-state! backfill-file))))
      (write-providers! ["different@example.invalid"])
      (cli/main! {:command :fetch :config config-file})
      (let [changed (store/read-state! backfill-file)]
        (is (not= (:fingerprint original) (:fingerprint changed)))
        (is (not= (:collection-id original) (:collection-id changed)))))))

(deftest provider-mode-change-keeps-backfill-cursors-and-uses-disposable-fetch-test
  (let [workspace (fixture/workspace! "follow-up-mode-fingerprint-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        state-file (str workspace "/follow-ups.edn")]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file state-file
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                  :providers [{:id :account :type :command :mailbox "All Mail"
                                               :search-command ["bb" "-e" "(println \"[]\")" "{page}"]
                                               :read-command ["bb" "-e" "(println \"null\")"]}]})
    (cli/main! {:command :backfill :config config-file})
    (let [old-state (store/read-state! backfill-file)
          old-directory (str workspace "/messages/" (:collection-id old-state))]
      (store/write-messages! old-directory
                             [{:provider :account :mailbox "All Mail" :envelope-id "old"
                               :message-id "<old@example.invalid>" :sent-at "2026-12-01T00:00:00Z"}])
      (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                    :providers [{:id :account :type :mcp :mailbox "All Mail"}]})
      (cli/main! {:command :fetch :config config-file})
      (let [coverage (:coverage (store/read-state! state-file))]
        (is (not= (:collection-id old-state) (:collection-id coverage)))
        (is (= (:fingerprint old-state) (:provider-fingerprint coverage)))
        (is (= [:account] (:pending-providers coverage)))
        (is (= old-state (store/read-state! backfill-file)))
        (is (= 1 (count (store/read-messages! old-directory))))))))

(deftest backfill-paths-fail-closed-on-blank-own-addresses-test
  (doseq [command [:backfill :fetch]]
    (let [workspace (fixture/workspace! "follow-up-backfill-owner-test")
          config-file (str workspace "/config.edn")]
      (spit config-file (pr-str {:locale-files []
                                 :messages-dir (str workspace "/messages")
                                 :state-file (str workspace "/follow-ups.edn")
                                 :backfill-file (str workspace "/backfill.edn")}))
      (fixture/configure-mail! config-file {:own-addresses ["   "]
                                    :providers [{:id :command-test :type :command :mailbox "All Mail"
                                                 :search-command ["bb" "-e" "(println \"[]\")"]
                                                 :read-command ["bb" "-e" "(println \"null\")"]}]})
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Configure own-addresses"
                            (cli/main! {:command command :config config-file}))
          (str command)))))

(deftest capped-id-less-chunk-reports-coverage-without-advancing-test
  (let [workspace (fixture/workspace! "follow-up-id-less-cap-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        backfill-file (str workspace "/backfill.edn")
        cursor-key [:command-test "All Mail"]]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file state-file
                               :backfill-file backfill-file
                               :backfill-chunk-size 1}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                  :providers [{:id :command-test :type :command :mailbox "All Mail"
                                               :search-command ["bb" "-e"
                                                                "(println \"{\\\"envelopes\\\":[{\\\"subject\\\":\\\"one\\\"},{\\\"subject\\\":\\\"two\\\"}]}\")" "{page}"]
                                               :read-command ["bb" "-e"
                                                              "(println \"{\\\"id\\\":\\\"one\\\",\\\"messageId\\\":\\\" \\\",\\\"date\\\":\\\"2026-12-01T00:00:00Z\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\")"]}]})
    (cli/main! {:command :backfill :config config-file})
    (is (zero? (get-in (store/read-state! backfill-file)
                       [:cursors cursor-key :processed-count])))
    (is (some #(str/includes? (:error %) "without an ID")
              (get-in (store/read-state! state-file) [:coverage :errors])))))

(deftest capped-backfill-uses-envelope-rfc-id-when-payload-is-blank-test
  (let [workspace (fixture/workspace! "follow-up-envelope-anchor-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        cursor-key [:command-test "All Mail"]]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file
                               :backfill-chunk-size 1}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                  :providers [{:id :command-test :type :command :mailbox "All Mail"
                                               :search-command ["bb" "-e"
                                                                "(println \"{\\\"envelopes\\\":[{\\\"id\\\":\\\"one\\\",\\\"messageId\\\":\\\"<envelope@example.invalid>\\\"},{\\\"id\\\":\\\"two\\\",\\\"messageId\\\":\\\"<two@example.invalid>\\\"}]}\")" "{page}"]
                                               :read-command ["bb" "-e"
                                                              "(println \"{\\\"id\\\":\\\"one\\\",\\\"messageId\\\":\\\" \\\",\\\"date\\\":\\\"2026-12-01T00:00:00Z\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\")"]}]})
    (cli/main! {:command :backfill :config config-file})
    (is (= {:processed-count 1 :last-message-id "<envelope@example.invalid>"}
           (select-keys (get-in (store/read-state! backfill-file) [:cursors cursor-key])
                        [:processed-count :last-message-id])))
    (is (not-any? #(str/includes? (:error %) "without an ID")
                  (get-in (store/read-state! (str workspace "/follow-ups.edn"))
                          [:coverage :errors])))))

(deftest backfill-page-cap-is-resumable-progress-across-multiple-pages-test
  (let [workspace (fixture/workspace! "follow-up-backfill-page-cap-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        cursor-key [:command-test "All Mail"]]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file
                               :backfill-chunk-size 1}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                  :providers [{:id :command-test :type :command :mailbox "All Mail"
                                               :max-pages 1
                                               :search-command ["bb" "-e"
                                                                "(println (if (= \"1\" (first *command-line-args*)) \"{\\\"envelopes\\\":[{\\\"id\\\":\\\"one\\\",\\\"messageId\\\":\\\"<one@example.invalid>\\\"}],\\\"nextPage\\\":\\\"2\\\"}\" \"{\\\"envelopes\\\":[{\\\"id\\\":\\\"two\\\",\\\"messageId\\\":\\\"<two@example.invalid>\\\"}]}\"))"
                                                                "{page}"]
                                               :read-command ["bb" "-e"
                                                              "(let [id (first *command-line-args*)] (println (str \"{\\\"id\\\":\\\"\" id \"\\\",\\\"messageId\\\":\\\"<\" id \"@example.invalid>\\\",\\\"date\\\":\\\"2026-12-01T00:00:00Z\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\")))"
                                                              "{message-id}"]}]})
    (cli/main! {:command :backfill :config config-file})
    (is (= {:processed-count 1 :last-message-id "<one@example.invalid>" :complete? false :resume-envelope-id "one"}
           (select-keys (get-in (store/read-state! backfill-file) [:cursors cursor-key])
                        [:processed-count :last-message-id :complete? :next-page :resume-envelope-id])))

    (cli/main! {:command :backfill :config config-file})
    (is (= {:processed-count 2 :last-message-id "<two@example.invalid>" :complete? true}
           (select-keys (get-in (store/read-state! backfill-file) [:cursors cursor-key])
                        [:processed-count :last-message-id :complete?])))))

(deftest oversized-page-cap-uses-within-page-rfc-before-next-page-test
  (let [workspace (fixture/workspace! "follow-up-within-page-resume-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        cursor-key [:command-test "All Mail"]
        collection-directory (fn []
                               (str workspace "/messages/"
                                    (:collection-id (store/read-state! backfill-file))))]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file
                               :backfill-chunk-size 2}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                  :providers [{:id :command-test :type :command :mailbox "All Mail"
                                               :max-pages 1
                                               :search-command ["bb" "-e"
                                                                "(println (if (= \"1\" (first *command-line-args*)) \"{\\\"envelopes\\\":[{\\\"id\\\":\\\"one\\\",\\\"messageId\\\":\\\"<one@example.invalid>\\\"},{\\\"id\\\":\\\"two\\\",\\\"messageId\\\":\\\"<two@example.invalid>\\\"},{\\\"id\\\":\\\"three\\\",\\\"messageId\\\":\\\"<three@example.invalid>\\\"}],\\\"nextPage\\\":\\\"2\\\"}\" \"{\\\"envelopes\\\":[{\\\"id\\\":\\\"four\\\",\\\"messageId\\\":\\\"<four@example.invalid>\\\"}]}\"))"
                                                                "{page}"]
                                               :read-command ["bb" "-e"
                                                              "(let [id (first *command-line-args*)] (println (str \"{\\\"id\\\":\\\"\" id \"\\\",\\\"messageId\\\":\\\"<\" id \"@example.invalid>\\\",\\\"date\\\":\\\"2026-12-01T00:00:00Z\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\")))"
                                                              "{message-id}"]}]})
    (cli/main! {:command :backfill :config config-file})
    (let [cursor (get-in (store/read-state! backfill-file) [:cursors cursor-key])]
      (is (= 2 (:processed-count cursor)))
      (is (= "<two@example.invalid>" (:last-message-id cursor)))
      (is (nil? (:next-page cursor)))
      (is (nil? (:page-complete? cursor))))
    (cli/main! {:command :backfill :config config-file})
    (let [cursor (get-in (store/read-state! backfill-file) [:cursors cursor-key])]
      (is (= 3 (:processed-count cursor)))
      (is (= "<three@example.invalid>" (:last-message-id cursor)))
      (is (= "three" (:resume-envelope-id cursor)))
      (is (nil? (:next-page cursor)))
      (is (= ["one" "two" "three"] (mapv :envelope-id (store/read-messages! (collection-directory))))))
    (cli/main! {:command :backfill :config config-file})
    (is (= ["one" "two" "three" "four"]
           (mapv :envelope-id (store/read-messages! (collection-directory)))))
    (is (= {:processed-count 4 :complete? true}
           (select-keys (get-in (store/read-state! backfill-file) [:cursors cursor-key])
                        [:processed-count :complete?])))
    (is (nil? (get-in (store/read-state! backfill-file) [:cursors cursor-key :next-page])))))

(deftest oversized-nonfirst-page-retains-current-page-token-until-complete-test
  (let [workspace (fixture/workspace! "follow-up-cross-page-resume-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        cursor-key [:command-test "All Mail"]
        envelope-json (fn [id]
                        (str "{\"id\":\"" id "\",\"messageId\":\"<" id "@example.invalid>\"}"))
        page-json (fn [ids next-page]
                    (str "{\"envelopes\":[" (str/join "," (mapv envelope-json ids)) "]"
                         (when next-page (str ",\"nextPage\":\"" next-page "\"")) "}"))]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file
                               :backfill-chunk-size 2}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                   :providers [{:id :command-test :type :command :mailbox "All Mail"
                                :max-pages 1
                                :search-command ["bb" "-e"
                                                 (str "(println (if (= \"1\" (first *command-line-args*)) "
                                                      (pr-str (page-json ["1" "2" "3"] "2"))
                                                      " " (pr-str (page-json ["4" "5" "6"] nil)) "))")
                                                 "{page}"]
                                :read-command ["bb" "-e"
                                               "(let [id (first *command-line-args*)] (println (str \"{\\\"id\\\":\\\"\" id \"\\\",\\\"messageId\\\":\\\"<\" id \"@example.invalid>\\\",\\\"date\\\":\\\"2026-12-01T00:00:00Z\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\")))"
                                               "{message-id}"]}]})
    (cli/main! {:command :backfill :config config-file})
    (cli/main! {:command :backfill :config config-file})
    (is (= 3 (get-in (store/read-state! backfill-file) [:cursors cursor-key :processed-count])))
    (is (= "3" (get-in (store/read-state! backfill-file) [:cursors cursor-key :resume-envelope-id])))
    (cli/main! {:command :backfill :config config-file})
    (is (= 5 (get-in (store/read-state! backfill-file) [:cursors cursor-key :processed-count])))
    (is (= "2" (get-in (store/read-state! backfill-file) [:cursors cursor-key :next-page])))
    (cli/main! {:command :backfill :config config-file})
    (let [state (store/read-state! backfill-file)
          messages (store/read-messages! (str workspace "/messages/" (:collection-id state)))]
      (is (= ["1" "2" "3" "4" "5" "6"] (mapv :envelope-id messages)))
      (is (= 6 (get-in state [:cursors cursor-key :processed-count])))
      (is (true? (get-in state [:cursors cursor-key :complete?]))))))

(deftest initially-empty-page-one-advances-token-without-rfc-anchor-test
  (let [workspace (fixture/workspace! "follow-up-empty-page-one-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        cursor-key [:command-test "All Mail"]]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                  :providers [{:id :command-test :type :command :mailbox "All Mail"
                                               :max-pages 1
                                               :search-command ["bb" "-e"
                                                                "(println (if (= \"1\" (first *command-line-args*)) \"{\\\"envelopes\\\":[],\\\"nextPage\\\":\\\"2\\\"}\" \"{\\\"envelopes\\\":[{\\\"id\\\":\\\"one\\\",\\\"messageId\\\":\\\"<one@example.invalid>\\\"}]}\"))"
                                                                "{page}"]
                                               :read-command ["bb" "-e"
                                                              "(println \"{\\\"id\\\":\\\"one\\\",\\\"messageId\\\":\\\"<one@example.invalid>\\\",\\\"date\\\":\\\"2026-12-01T00:00:00Z\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\")"]}]})
    (cli/main! {:command :backfill :config config-file})
    (let [cursor (get-in (store/read-state! backfill-file) [:cursors cursor-key])]
      (is (zero? (:processed-count cursor)))
      (is (nil? (:last-message-id cursor)))
      (is (= "2" (:next-page cursor)))
      (is (true? (:page-complete? cursor))))
    (cli/main! {:command :backfill :config config-file})
    (is (true? (get-in (store/read-state! backfill-file) [:cursors cursor-key :complete?])))
    (is (= 1 (:processed-count (get-in (store/read-state! backfill-file) [:cursors cursor-key]))))))

(deftest a-page-with-nothing-after-its-anchor-reads-on-to-the-next-page-test
  (let [workspace (fixture/workspace! "follow-up-zero-after-filter-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        cursor-key [:command-test "All Mail"]
        provider-config {:own-addresses ["owner@example.invalid"]
                         :providers [{:id :command-test :type :command :mailbox "All Mail"
                                      :max-pages 1
                                      :search-command ["bb" "-e"
                                                       (str "(println (if (= \"2\" (first *command-line-args*)) "
                                                            "\"{\\\"envelopes\\\":[{\\\"id\\\":\\\"one\\\",\\\"messageId\\\":\\\"<one@example.invalid>\\\"}],\\\"nextPage\\\":\\\"3\\\"}\" "
                                                            "\"{\\\"envelopes\\\":[{\\\"id\\\":\\\"two\\\",\\\"messageId\\\":\\\"<two@example.invalid>\\\"}]}\"))")
                                                       "{page}"]
                                      :read-command ["bb" "-e"
                                                     "(println \"{\\\"id\\\":\\\"two\\\",\\\"messageId\\\":\\\"<two@example.invalid>\\\",\\\"date\\\":\\\"2026-12-01T00:00:00Z\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\")"]}]}]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file
                               :backfill-chunk-size 2}))
    (fixture/configure-mail! config-file provider-config)
    (store/save-state! backfill-file
                       {:collection-id "synthetic-collection"
                        :fingerprint (cli/provider-fingerprint provider-config)
                        :cursors {cursor-key (assoc (backfill/initial-cursor)
                                                    :last-message-id "<one@example.invalid>"
                                                    :next-page "2" :page-complete? false)}})
    (cli/main! {:command :backfill :config config-file})
    (let [cursor (get-in (store/read-state! backfill-file) [:cursors cursor-key])]
      (is (= 1 (:processed-count cursor)))
      (is (= "<two@example.invalid>" (:last-message-id cursor)))
      (is (true? (:complete? cursor))))
    (is (= ["two"] (mapv :envelope-id
                         (store/read-messages! (str workspace "/messages/synthetic-collection")))))))

(deftest provider-rejected-page-token-reports-coverage-and-falls-back-to-page-one-test
  (let [workspace (fixture/workspace! "follow-up-invalid-page-token-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        backfill-file (str workspace "/backfill.edn")
        cursor-key [:command-test "All Mail"]
        provider-config {:own-addresses ["owner@example.invalid"]
                         :providers [{:id :command-test :type :command :mailbox "All Mail"
                                      :search-command ["bb" "-e"
                                                       "(when (= \"invalid\" (first *command-line-args*)) (throw (ex-info \"bad page token\" {}))) (println \"{\\\"envelopes\\\":[{\\\"id\\\":\\\"one\\\",\\\"messageId\\\":\\\"<one@example.invalid>\\\"}]}\")"
                                                       "{page}"]
                                      :read-command ["bb" "-e"
                                                     "(println \"{\\\"id\\\":\\\"one\\\",\\\"messageId\\\":\\\"<one@example.invalid>\\\",\\\"date\\\":\\\"2026-12-01T00:00:00Z\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\")"]}]}]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file state-file
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file provider-config)
    (store/save-state! backfill-file
                       {:collection-id "synthetic-collection"
                        :fingerprint (cli/provider-fingerprint provider-config)
                        :cursors {cursor-key (assoc (backfill/initial-cursor)
                                                    :processed-count 7
                                                    :last-message-id "<unreachable@example.invalid>"
                                                    :incremental-continuation-message-id "<stale@example.invalid>"
                                                    :next-page "invalid" :page-complete? true)}})
    (cli/main! {:command :backfill :config config-file})
    (is (some #(= :search (:phase %)) (get-in (store/read-state! state-file) [:coverage :errors])))
    (is (some #(str/includes? (:error %) "page token failed; falling back to page one")
              (get-in (store/read-state! state-file) [:coverage :errors])))
    (is (nil? (get-in (store/read-state! backfill-file) [:cursors cursor-key :next-page])))
    (is (nil? (get-in (store/read-state! backfill-file) [:cursors cursor-key :last-message-id])))
    (is (zero? (get-in (store/read-state! backfill-file) [:cursors cursor-key :processed-count])))
    (is (nil? (get-in (store/read-state! backfill-file)
                      [:cursors cursor-key :incremental-continuation-message-id])))
    (cli/main! {:command :backfill :config config-file})
    (is (true? (get-in (store/read-state! backfill-file) [:cursors cursor-key :complete?])))
    (is (= ["one"] (mapv :envelope-id
                         (store/read-messages! (str workspace "/messages/synthetic-collection")))))))

(deftest incremental-token-rejection-restarts-only-the-incremental-pass-test
  (let [workspace (fixture/workspace! "follow-up-incremental-token-rejection-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        backfill-file (str workspace "/backfill.edn")
        cursor-key [:command-test "All Mail"]
        provider-config {:own-addresses ["owner@example.invalid"]
                         :providers [{:id :command-test :type :command :mailbox "All Mail"
                                      :search-command ["bb" "-e"
                                                       (str "(when (= \"invalid\" (first *command-line-args*)) "
                                                            "(binding [*out* *err*] (println \"bad page token\")) (System/exit 4)) "
                                                            "(println " (pr-str (json/write-str
                                                                                 {:envelopes [{:id "new" :messageId "<new@example.invalid>"}
                                                                                              {:id "anchor" :messageId "<anchor@example.invalid>"}]}))
                                                            ")")
                                                       "{page}"]
                                      :read-command ["bb" "-e"
                                                     (str "(require '[clojure.data.json :as json]) "
                                                          "(println (json/write-str {:id \"new\" :messageId \"<new@example.invalid>\" "
                                                          ":date \"2026-12-01T00:00:00Z\" :from {:email \"friend@example.invalid\"}}))")
                                                     "{message-id}"]}]}
        finished-backfill (assoc (backfill/initial-cursor)
                                 :complete? true :phase :incremental :processed-count 42
                                 :last-message-id "<backfill@example.invalid>"
                                 :last-sent-at "2020-01-01T00:00:00Z"
                                 :updated-at "2026-12-01T00:00:00Z")
        stored-cursor (assoc finished-backfill
                             :next-page "invalid" :page-complete? false
                             :incremental-last-message-id "<anchor@example.invalid>"
                             :incremental-continuation-message-id "<stale@example.invalid>"
                             :incremental-continuation-sent-at "2026-12-01T00:00:00Z")]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file state-file
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file provider-config)
    (store/save-state! backfill-file
                       {:collection-id "synthetic-collection"
                        :fingerprint (cli/provider-fingerprint provider-config)
                        :cursors {cursor-key stored-cursor}})
    (cli/main! {:command :fetch :config config-file})
    (is (= (dissoc stored-cursor :next-page :page-complete?
                   :incremental-continuation-message-id :incremental-continuation-sent-at)
           (get-in (store/read-state! backfill-file) [:cursors cursor-key])))
    (is (= [[:command-test :search-failed true]]
           (mapv (juxt :provider :gap :page-token-rejected?)
                 (get-in (store/read-state! state-file) [:coverage :errors]))))
    (cli/main! {:command :fetch :config config-file})
    (is (= (assoc finished-backfill :incremental-last-message-id "<new@example.invalid>")
           (select-keys (get-in (store/read-state! backfill-file) [:cursors cursor-key])
                        (conj (keys finished-backfill) :incremental-last-message-id))))
    (is (empty? (get-in (store/read-state! state-file) [:coverage :errors])))))

(deftest transient-later-page-failure-preserves-history-and-cursor-test
  (let [workspace (fixture/workspace! "follow-up-transient-search-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        backfill-file (str workspace "/backfill.edn")
        collection-id "synthetic-collection"
        collection-directory (str workspace "/messages/" collection-id)
        cursor-key [:command-test "All Mail"]
        prior-cursor (assoc (backfill/initial-cursor)
                            :complete? true :phase :incremental :processed-count 1
                            :last-message-id "<old@example.invalid>"
                            :incremental-last-message-id "<old@example.invalid>"
                            :next-page "1" :page-complete? true)
        provider-config {:own-addresses ["owner@example.invalid"]
                         :providers [{:id :command-test :type :command :mailbox "All Mail"
                                      :search-command ["bb" "-e"
                                                       "(if (= \"1\" (first *command-line-args*)) (println \"{\\\"envelopes\\\":[{\\\"id\\\":\\\"new\\\"}],\\\"nextPage\\\":\\\"2\\\"}\") (throw (ex-info \"temporary outage for recipient@example.invalid\" {})))"
                                                       "{page}"]
                                      :read-command ["bb" "-e"
                                                     "(println \"{\\\"id\\\":\\\"new\\\",\\\"messageId\\\":\\\"<new@example.invalid>\\\",\\\"threadId\\\":\\\"thread-new\\\",\\\"date\\\":\\\"2026-12-01T00:00:00Z\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\")"]}]}]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file state-file
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file provider-config)
    (store/save-state! backfill-file
                       {:collection-id collection-id
                        :fingerprint (cli/provider-fingerprint provider-config)
                        :cursors {cursor-key prior-cursor}})
    (store/write-messages! collection-directory
                           [{:provider :command-test :mailbox "All Mail" :envelope-id "old"
                             :message-id "<old@example.invalid>" :thread-id "thread-old"
                             :sent-at "2026-12-01T00:00:00Z"}])
    (cli/main! {:command :fetch :config config-file})
    (is (= prior-cursor (get-in (store/read-state! backfill-file) [:cursors cursor-key])))
    (is (= #{"old" "new"}
           (set (map :envelope-id (store/read-messages! collection-directory)))))
    (let [coverage (:coverage (store/read-state! state-file))]
      (is (false? (:complete? coverage)))
      (is (some #(= :search (:phase %)) (:errors coverage)))
      (is (not (str/includes? (pr-str coverage) "recipient@example.invalid"))))))

(deftest blank-stored-page-token-recovers-with-explicit-coverage-test
  (let [workspace (fixture/workspace! "follow-up-blank-token-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        backfill-file (str workspace "/backfill.edn")
        cursor-key [:command-test "All Mail"]
        provider-config {:own-addresses ["owner@example.invalid"]
                         :providers [{:id :command-test :type :command :mailbox "All Mail"
                                      :search-command ["bb" "-e"
                                                       "(println \"{\\\"envelopes\\\":[{\\\"id\\\":\\\"one\\\",\\\"messageId\\\":\\\"<one@example.invalid>\\\"}]}\")"
                                                       "{page}"]
                                      :read-command ["bb" "-e"
                                                     "(println \"{\\\"id\\\":\\\"one\\\",\\\"messageId\\\":\\\"<one@example.invalid>\\\",\\\"date\\\":\\\"2026-12-01T00:00:00Z\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\")"]}]}]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file state-file
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file provider-config)
    (store/save-state! backfill-file
                       {:collection-id "synthetic-collection"
                        :fingerprint (cli/provider-fingerprint provider-config)
                        :cursors {cursor-key (assoc (backfill/initial-cursor) :next-page "   " :page-complete? false)}})
    (cli/main! {:command :backfill :config config-file})
    (is (some #(= "Blank provider page token; recovered at page one" (:error %))
              (get-in (store/read-state! state-file) [:coverage :errors])))
    (is (false? (get-in (store/read-state! state-file) [:coverage :complete?])))
    (is (nil? (get-in (store/read-state! backfill-file) [:cursors cursor-key :next-page])))
    (cli/main! {:command :backfill :config config-file})
    (is (true? (get-in (store/read-state! backfill-file) [:cursors cursor-key :complete?])))
    (is (= 1 (count (store/read-messages! (str workspace "/messages/synthetic-collection")))))))

(deftest cap-plus-envelope-read-failure-advances-to-the-failed-read-and-retries-it-test
  (let [workspace (fixture/workspace! "follow-up-read-token-retry-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        repaired-file (str workspace "/read-repaired")
        cursor-key [:command-test "All Mail"]
        provider-config {:own-addresses ["owner@example.invalid"]
                         :providers [{:id :command-test :type :command :mailbox "All Mail"
                                      :max-pages 1
                                      :search-command ["bb" "-e"
                                                       "(println (if (= \"1\" (first *command-line-args*)) \"{\\\"envelopes\\\":[{\\\"id\\\":\\\"one\\\",\\\"messageId\\\":\\\"<one@example.invalid>\\\"},{\\\"id\\\":\\\"two\\\",\\\"messageId\\\":\\\"<two@example.invalid>\\\"},{\\\"id\\\":\\\"three\\\",\\\"messageId\\\":\\\"<three@example.invalid>\\\"}],\\\"nextPage\\\":\\\"2\\\"}\" \"{\\\"envelopes\\\":[{\\\"id\\\":\\\"four\\\",\\\"messageId\\\":\\\"<four@example.invalid>\\\"}]}\"))"
                                                       "{page}"]
                                      :read-command ["bb" "-e"
                                                     (str "(let [id (first *command-line-args*)] "
                                                          "(when (and (= id \"three\") (not (.exists (java.io.File. " (pr-str repaired-file) ")))) "
                                                          "(throw (ex-info \"read failed\" {}))) "
                                                          "(println (str \"{\\\"id\\\":\\\"\" id \"\\\",\\\"messageId\\\":\\\"<\" id \"@example.invalid>\\\",\\\"date\\\":\\\"2026-12-01T00:00:00Z\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\")))")
                                                     "{message-id}"]}]}]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file
                               :backfill-chunk-size 2}))
    (fixture/configure-mail! config-file provider-config)
    (store/save-state! backfill-file
                       {:collection-id "synthetic-collection"
                        :fingerprint (cli/provider-fingerprint provider-config)
                        :cursors {cursor-key (assoc (backfill/initial-cursor)
                                                    :processed-count 1
                                                    :last-message-id "<one@example.invalid>"
                                                    :next-page "1" :page-complete? false
                                                    :incremental-continuation-message-id "<sentinel@example.invalid>")}})
    (store/write-messages! (str workspace "/messages/synthetic-collection")
                           [{:provider :command-test :mailbox "All Mail" :envelope-id "one"
                             :message-id "<one@example.invalid>" :sent-at "2026-12-01T00:00:00Z"}])
    (cli/main! {:command :backfill :config config-file})
    (let [cursor (get-in (store/read-state! backfill-file) [:cursors cursor-key])]
      (is (= 2 (:processed-count cursor)))
      (is (= "<two@example.invalid>" (:last-message-id cursor)))
      (is (= "1" (:next-page cursor)))
      (is (false? (:page-complete? cursor)))
      (is (= "two" (:resume-envelope-id cursor)))
      (is (= "<sentinel@example.invalid>" (:incremental-continuation-message-id cursor))))
    (is (some #(= "Read failed; the next run resumes at it" (:note %))
              (get-in (store/read-state! (str workspace "/follow-ups.edn")) [:coverage :notes])))
    (spit repaired-file "ready")
    (cli/main! {:command :backfill :config config-file})
    (cli/main! {:command :backfill :config config-file})
    (is (= ["one" "two" "three" "four"]
           (mapv :envelope-id
                 (store/read-messages! (str workspace "/messages/synthetic-collection")))))
    (is (true? (get-in (store/read-state! backfill-file) [:cursors cursor-key :complete?])))))

(deftest rfc-only-envelope-read-failure-preserves-current-page-token-test
  (let [workspace (fixture/workspace! "follow-up-rfc-only-read-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        backfill-file (str workspace "/backfill.edn")
        repaired-file (str workspace "/read-repaired")
        cursor-key [:command-test "All Mail"]
        provider-config {:own-addresses ["owner@example.invalid"]
                         :providers [{:id :command-test :type :command :mailbox "All Mail"
                                      :max-envelopes 1 :max-pages 1
                                      :search-command ["bb" "-e"
                                                       "(println (if (= \"1\" (first *command-line-args*)) \"{\\\"envelopes\\\":[{\\\"messageId\\\":\\\"<rfc-only@example.invalid>\\\"}],\\\"nextPage\\\":\\\"2\\\"}\" \"{\\\"envelopes\\\":[{\\\"id\\\":\\\"two\\\",\\\"messageId\\\":\\\"<two@example.invalid>\\\"}]}\"))"
                                                       "{page}"]
                                      :read-command ["bb" "-e"
                                                     (str "(require '[clojure.data.json :as json]) (let [id (first *command-line-args*)] "
                                                          "(when (and (= id \"<rfc-only@example.invalid>\") (not (.exists (java.io.File. " (pr-str repaired-file) ")))) "
                                                          "(throw (ex-info \"read failed\" {}))) "
                                                          "(println (json/write-str {:id id :messageId (if (str/starts-with? id \"<\") id (str \"<\" id \"@example.invalid>\")) :date \"2026-12-01T00:00:00Z\" :from {:email \"friend@example.invalid\"}})))")
                                                     "{message-id}"]}]}]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file state-file
                               :backfill-file backfill-file
                               :backfill-chunk-size 1}))
    (fixture/configure-mail! config-file provider-config)
    (store/save-state! backfill-file
                       {:collection-id "synthetic-collection"
                        :fingerprint (cli/provider-fingerprint provider-config)
                        :cursors {cursor-key (assoc (backfill/initial-cursor)
                                                    :next-page "1" :page-complete? false
                                                    :incremental-continuation-message-id "<sentinel@example.invalid>")}})
    (cli/main! {:command :backfill :config config-file})
    (is (some #(= "Read failed; the next run resumes at it" (:note %))
              (get-in (store/read-state! state-file) [:coverage :notes])))
    (let [cursor (get-in (store/read-state! backfill-file) [:cursors cursor-key])]
      (is (= "1" (:next-page cursor)))
      (is (= "<sentinel@example.invalid>" (:incremental-continuation-message-id cursor))))
    (spit repaired-file "ready")
    (cli/main! {:command :backfill :config config-file})
    (cli/main! {:command :backfill :config config-file})
    (is (true? (get-in (store/read-state! backfill-file) [:cursors cursor-key :complete?])))
    (is (= ["<rfc-only@example.invalid>" "<two@example.invalid>"]
           (mapv :message-id (store/read-messages! (str workspace "/messages/synthetic-collection")))))))

(deftest backfill-preserves-configured-query-terms-test
  (let [workspace (fixture/workspace! "follow-up-backfill-query-test")
        config-file (str workspace "/config.edn")
        query-file (str workspace "/query.edn")]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file (str workspace "/backfill.edn")}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                  :query-terms ["-is:draft" "subject:diploma"]
                                  :providers [{:id :command-test :type :command :mailbox "All Mail"
                                               :search-command ["bb" "-e"
                                                                (str "(spit " (pr-str query-file)
                                                                     " (pr-str *command-line-args*)) (println \"[]\")")
                                                                "--query" "{query-terms}" "--page" "{page}"]
                                               :read-command ["bb" "-e" "(println \"null\")"]}]})
    (cli/main! {:command :backfill :config config-file})
    (is (= ["--query" "-is:draft subject:diploma" "--page" "1"]
           (read-string (slurp query-file))))))

(deftest incremental-dedup-prefers-stable-rfc-message-id-test
  (let [workspace (fixture/workspace! "follow-up-rfc-dedup-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        collection-id "synthetic-collection"
        collection-directory (str workspace "/messages/" collection-id)
        cursor-key [:command-test "All Mail"]]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                  :providers [{:id :command-test :type :command :mailbox "All Mail"
                                               :search-command ["bb" "-e"
                                                                "(println \"[{\\\"id\\\":\\\"new-envelope\\\",\\\"messageId\\\":\\\"<same@example.invalid>\\\"}]\")" "{page}"]
                                               :read-command ["bb" "-e"
                                                              "(println \"{\\\"id\\\":\\\"new-envelope\\\",\\\"messageId\\\":\\\"<same@example.invalid>\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"},\\\"date\\\":\\\"2026-12-01T00:00:00Z\\\"}\")"]}]})
    (store/save-state! backfill-file
                       {:collection-id collection-id
                        :fingerprint (cli/provider-fingerprint (fixture/mail-identity config-file))
                        :cursors {cursor-key (assoc (backfill/initial-cursor)
                                                    :complete? true :phase :incremental)}})
    (store/write-messages! collection-directory
                           [{:provider :command-test :mailbox "All Mail"
                             :envelope-id "old-envelope" :message-id "<same@example.invalid>"
                             :thread-id "old-thread" :sent-at "2026-12-01T00:00:00Z"
                             :subject "Synthetic"}])
    (cli/main! {:command :fetch :config config-file})
    (is (= 1 (count (store/read-messages! collection-directory))))
    (is (= ["old-envelope"] (mapv :envelope-id (store/read-messages! collection-directory))))))

(deftest persistent-fetch-reports-deduplicated-append-count-test
  (let [workspace (fixture/workspace! "follow-up-append-count-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        cursor-key [:command-test "All Mail"]
        provider-config {:own-addresses ["owner@example.invalid"]
                         :providers [{:id :command-test :type :command :mailbox "All Mail"
                                      :search-command ["bb" "-e"
                                                       "(println \"{\\\"envelopes\\\":[{\\\"id\\\":\\\"one\\\",\\\"messageId\\\":\\\"<same@example.invalid>\\\"},{\\\"id\\\":\\\"two\\\",\\\"messageId\\\":\\\"<same@example.invalid>\\\"}]}\")" "{page}"]
                                      :read-command ["bb" "-e"
                                                     "(let [id (first *command-line-args*)] (println (str \"{\\\"id\\\":\\\"\" id \"\\\",\\\"messageId\\\":\\\"<same@example.invalid>\\\",\\\"date\\\":\\\"2026-12-01T00:00:00Z\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\")))"
                                                     "{message-id}"]}]}]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file provider-config)
    (store/save-state! backfill-file
                       {:collection-id "synthetic-collection"
                        :fingerprint (cli/provider-fingerprint provider-config)
                        :cursors {cursor-key (assoc (backfill/initial-cursor) :complete? true :phase :incremental)}})
    (let [output (read-string (with-out-str
                                (cli/main! {:command :fetch :config config-file})))]
      (is (= 1 (:messages-written output))))
    (is (= 1 (count (store/read-messages! (str workspace "/messages/synthetic-collection")))))))

(deftest persistent-id-less-messages-retain-distinct-envelope-identities-test
  (let [workspace (fixture/workspace! "follow-up-id-less-identity-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        cursor-key [:command-test "All Mail"]
        provider-config {:own-addresses ["owner@example.invalid"]
                         :providers [{:id :command-test :type :command :mailbox "All Mail"
                                      :search-command ["bb" "-e"
                                                       "(println \"[{\\\"id\\\":\\\"one\\\"},{\\\"id\\\":\\\"two\\\"}]\")" "{page}"]
                                      :read-command ["bb" "-e"
                                                     "(let [id (first *command-line-args*)] (println (str \"{\\\"id\\\":\\\"\" id \"\\\",\\\"messageId\\\":\\\" \\\",\\\"date\\\":\\\"2026-12-01T00:00:00Z\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\")))"
                                                     "{message-id}"]}]}]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file provider-config)
    (store/save-state! backfill-file
                       {:collection-id "synthetic-collection"
                        :fingerprint (cli/provider-fingerprint provider-config)
                        :cursors {cursor-key (assoc (backfill/initial-cursor) :complete? true :phase :incremental)}})
    (cli/main! {:command :fetch :config config-file})
    (is (= ["one" "two"]
           (mapv :envelope-id (store/read-messages! (str workspace "/messages/synthetic-collection")))))))

(deftest repeated-rfc-ids-within-one-provider-result-are-deduplicated-test
  (let [workspace (fixture/workspace! "follow-up-provider-dedup-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        collection-id "synthetic-collection"
        collection-directory (str workspace "/messages/" collection-id)]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                  :providers [{:id :command-test :type :command :mailbox "All Mail"
                                               :search-command ["bb" "-e"
                                                                "(println \"{\\\"envelopes\\\":[{\\\"id\\\":\\\"one\\\",\\\"messageId\\\":\\\"<same@example.invalid>\\\"},{\\\"id\\\":\\\"two\\\",\\\"messageId\\\":\\\"<same@example.invalid>\\\"}]}\")" "{page}"]
                                               :read-command ["bb" "-e"
                                                              "(let [id (first *command-line-args*)] (println (str \"{\\\"id\\\":\\\"\" id \"\\\",\\\"messageId\\\":\\\"<same@example.invalid>\\\",\\\"date\\\":\\\"2026-12-01T00:00:00Z\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\")))"
                                                              "{message-id}"]}]})
    (store/save-state! backfill-file
                       {:collection-id collection-id
                        :fingerprint (cli/provider-fingerprint (fixture/mail-identity config-file))
                        :cursors {}})
    (cli/main! {:command :backfill :config config-file})
    (is (= 1 (count (store/read-messages! collection-directory))))))

(deftest repeated-rfc-ids-within-one-mcp-staging-array-are-deduplicated-test
  (let [workspace (fixture/workspace! "follow-up-mcp-dedup-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        staged-file (str workspace "/mcp-messages.json")]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file state-file}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                  :providers [{:id :gmail :type :mcp :mailbox "All Mail"}]})
    (cli/main! {:command :fetch :config config-file})
    (let [coverage (:coverage (store/read-state! state-file))
          collection-directory (str workspace "/messages/" (:collection-id coverage))]
      (fixture/staged-file! staged-file
                            {:pages [{:envelopes [{:id "one" :messageId "<same@example.invalid>"}
                                                  {:id "two" :messageId "<same@example.invalid>"}]}]
                             :reads (mapv (fn [id] {:id id :messageId "<same@example.invalid>"
                                                    :date "2026-12-01T00:00:00Z"
                                                    :from {:email "friend@example.invalid"}})
                                          ["one" "two"])})
      (cli/main! {:command :stage :config config-file
                  :provider-id :gmail :collection-id (:collection-id coverage)
                  :staged-file staged-file})
      (is (= 1 (count (store/read-messages! collection-directory))))
      (is (= ["one"] (mapv :envelope-id (store/read-messages! collection-directory)))))))

(deftest persistent-rfc-dedup-is-scoped-to-provider-and-mailbox-test
  (let [workspace (fixture/workspace! "follow-up-provider-rfc-scope-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        descriptor (fn [provider-id mailbox]
                     {:id provider-id :type :command :mailbox mailbox
                      :search-command ["bb" "-e"
                                       "(require '[clojure.data.json :as json]) (println (json/write-str {:envelopes [{:id \"shared\" :messageId \"<same@example.invalid>\"}]}))" "{page}"]
                      :read-command ["bb" "-e"
                                     "(require '[clojure.data.json :as json]) (let [[mailbox id] *command-line-args*] (println (json/write-str {:id id :messageId \"<same@example.invalid>\" :threadId (str \"thread-\" mailbox) :date \"2026-12-01T00:00:00Z\" :from {:email \"friend@example.invalid\"}})))"
                                     "{mailbox}" "{message-id}"]})
        provider-config {:own-addresses ["owner@example.invalid"]
                         :providers [(descriptor :provider-a "A") (descriptor :provider-b "B")]}
        initial-complete (assoc (backfill/initial-cursor) :complete? true :phase :incremental)]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file provider-config)
    (store/save-state! backfill-file
                       {:collection-id "synthetic-collection"
                        :fingerprint (cli/provider-fingerprint provider-config)
                        :cursors {[:provider-a "A"] initial-complete
                                  [:provider-b "B"] initial-complete}})
    (cli/main! {:command :fetch :config config-file})
    (let [messages (store/read-messages! (str workspace "/messages/synthetic-collection"))]
      (is (= 2 (count messages)))
      (is (= #{["provider-a" "A" "thread-A"] ["provider-b" "B" "thread-B"]}
             (set (map (juxt :provider :mailbox :thread-id) messages)))))))

(deftest mcp-rfc-dedup-is-scoped-to-provider-and-mailbox-test
  (let [workspace (fixture/workspace! "follow-up-mcp-rfc-scope-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        provider-config {:own-addresses ["owner@example.invalid"]
                         :providers [{:id :provider-a :type :mcp :mailbox "A"}
                                     {:id :provider-b :type :mcp :mailbox "B"}]}]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file state-file}))
    (fixture/configure-mail! config-file provider-config)
    (cli/main! {:command :fetch :config config-file})
    (let [coverage (:coverage (store/read-state! state-file))
          stage! (fn [provider-id thread-id]
                   (let [staged-file (str workspace "/" (name provider-id) ".json")]
                     (fixture/staged-file! staged-file
                                           {:pages [{:envelopes [{:id "1" :messageId "<same@example.invalid>"}]}]
                                            :reads [{:id "1" :messageId "<same@example.invalid>"
                                                     :threadId thread-id :date "2026-12-01T00:00:00Z"
                                                     :from {:email "friend@example.invalid"}}]})
                     (cli/main! {:command :stage :config config-file
                                 :provider-id provider-id :collection-id (:collection-id coverage)
                                 :staged-file staged-file})))]
      (stage! :provider-a "thread-A")
      (stage! :provider-b "thread-B")
      (let [messages (store/read-messages! (str workspace "/messages/" (:collection-id coverage)))]
        (is (= 2 (count messages)))
        (is (= #{["provider-a" "A" "thread-A"] ["provider-b" "B" "thread-B"]}
               (set (map (juxt :provider :mailbox :thread-id) messages))))))))

(deftest incremental-checkpoints-match-provider-and-mailbox-test
  (let [workspace (fixture/workspace! "follow-up-mailbox-checkpoint-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        collection-id "synthetic-collection"
        descriptor (fn [mailbox]
                     {:id (if (= "A" mailbox) :provider-a :provider-b) :type :command :mailbox mailbox
                      :search-command ["bb" "-e"
                                       (str "(println (if (= \"A\" (first *command-line-args*)) "
                                            "\"[{\\\"id\\\":\\\"a\\\",\\\"messageId\\\":\\\"<a@example.invalid>\\\"}]\" "
                                            "\"[{\\\"id\\\":\\\"b\\\",\\\"messageId\\\":\\\"<b@example.invalid>\\\"}]\"))")
                                       "{mailbox}" "{page}"]
                      :read-command ["bb" "-e"
                                     (str "(println (if (= \"A\" (first *command-line-args*)) "
                                          "\"{\\\"id\\\":\\\"a\\\",\\\"messageId\\\":\\\"<a@example.invalid>\\\",\\\"date\\\":\\\"2026-12-01T00:00:00Z\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\" "
                                          "\"{\\\"id\\\":\\\"b\\\",\\\"messageId\\\":\\\"<b@example.invalid>\\\",\\\"date\\\":\\\"2026-12-02T00:00:00Z\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\"))")
                                     "{mailbox}" "{message-id}"]})
        initial-complete (assoc (backfill/initial-cursor) :complete? true :phase :incremental)]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                  :providers [(descriptor "A") (descriptor "B")]})
    (store/save-state! backfill-file
                       {:collection-id collection-id
                        :fingerprint (cli/provider-fingerprint (fixture/mail-identity config-file))
                        :cursors {[:provider-a "A"] initial-complete
                                  [:provider-b "B"] initial-complete}})
    (cli/main! {:command :fetch :config config-file})
    (let [cursors (:cursors (store/read-state! backfill-file))]
      (is (= "<a@example.invalid>"
             (get-in cursors [[:provider-a "A"] :incremental-last-message-id])))
      (is (= "<b@example.invalid>"
             (get-in cursors [[:provider-b "B"] :incremental-last-message-id]))))))

(deftest json-query-placeholder-carries-only-query-terms-test
  (let [workspace (fixture/workspace! "follow-up-query-privacy-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        query-files (mapv #(str workspace "/query-" % ".edn") ["a" "b"])
        descriptors (mapv (fn [provider-id query-file]
                            {:id provider-id :type :command :mailbox (str "Private " provider-id)
                             :search-command ["bb" "-e"
                                              (str "(spit " (pr-str query-file)
                                                   " (pr-str *command-line-args*)) (println \"[]\")")
                                              "--json" "{query}" "{page}"]
                             :read-command ["bb" "-e" "(println \"null\")"]})
                          [:provider-a :provider-b] query-files)
        provider-config {:own-addresses ["owner@example.invalid"] :query-terms ["-is:draft"]
                         :providers descriptors}
        cursor (fn [provider-id]
                 (assoc (backfill/initial-cursor)
                        :complete? true :phase :incremental
                        :incremental-last-message-id (str "<" provider-id "@example.invalid>")
                        :incremental-last-sent-at "2026-12-10T00:00:00Z"))]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file provider-config)
    (store/save-state! backfill-file
                       {:collection-id "synthetic-collection"
                        :fingerprint (cli/provider-fingerprint provider-config)
                        :cursors (into {} (map (fn [descriptor]
                                                 [[(:id descriptor) (:mailbox descriptor)] (cursor (:id descriptor))])
                                               descriptors))})
    (cli/main! {:command :fetch :config config-file})
    (doseq [query-file query-files]
      (let [captured (read-string (slurp query-file))
            captured-query (json/read-str (second captured) :key-fn keyword)]
        (is (= ["--json" "1"] [(first captured) (last captured)]))
        (is (= {:query-terms ["-is:draft"]} captured-query))
        (is (not (str/includes? (second captured) "example.invalid")))))))

(deftest empty-backfill-supports-generic-oversized-incremental-continuation-test
  (let [workspace (fixture/workspace! "follow-up-empty-incremental-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        search-file (str workspace "/search.json")
        cursor-key [:command-test "All Mail"]]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                  :providers [{:id :command-test :type :command :mailbox "All Mail"
                                               :max-envelopes 2
                                               :search-command ["bb" "-e"
                                                                (str "(println (slurp " (pr-str search-file) "))") "{page}"]
                                               :read-command ["bb" "-e"
                                                              "(let [id (first *command-line-args*)] (println (str \"{\\\"id\\\":\\\"\" id \"\\\",\\\"messageId\\\":\\\"<\" id \"@example.invalid>\\\",\\\"date\\\":\\\"2026-12-10T00:00:00Z\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\")))"
                                                              "{message-id}"]}]})
    (spit search-file "[]")
    (cli/main! {:command :backfill :config config-file})
    (spit search-file
          (json/write-str {:envelopes (mapv (fn [id] {:id id :messageId (str "<" id "@example.invalid>")})
                                            ["new-three" "new-two" "new-one"])}))
    (cli/main! {:command :fetch :config config-file})
    (let [cursor (get-in (store/read-state! backfill-file) [:cursors cursor-key])]
      (is (nil? (:incremental-last-message-id cursor)))
      (is (= "<new-two@example.invalid>" (:incremental-continuation-message-id cursor)))
      (is (= 2 (count (store/read-messages! (str workspace "/messages/"
                                                 (:collection-id (store/read-state! backfill-file))))))))
    (cli/main! {:command :fetch :config config-file})
    (let [cursor (get-in (store/read-state! backfill-file) [:cursors cursor-key])]
      (is (= "<new-three@example.invalid>" (:incremental-last-message-id cursor)))
      (is (nil? (:incremental-continuation-message-id cursor)))
      (is (= 3 (count (store/read-messages! (str workspace "/messages/"
                                                 (:collection-id (store/read-state! backfill-file))))))))))

(deftest incremental-filtered-empty-page-advances-token-without-rfc-anchor-test
  (let [workspace (fixture/workspace! "follow-up-incremental-empty-page-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        cursor-key [:command-test "All Mail"]
        provider-config {:own-addresses ["owner@example.invalid"]
                         :providers [{:id :command-test :type :command :mailbox "All Mail"
                                      :max-pages 1
                                      :search-command ["bb" "-e"
                                                       "(println (if (= \"1\" (first *command-line-args*)) \"{\\\"envelopes\\\":[],\\\"nextPage\\\":\\\"2\\\"}\" \"{\\\"envelopes\\\":[{\\\"id\\\":\\\"one\\\",\\\"messageId\\\":\\\"<one@example.invalid>\\\"}]}\"))"
                                                       "{page}"]
                                      :read-command ["bb" "-e"
                                                     "(println \"{\\\"id\\\":\\\"one\\\",\\\"messageId\\\":\\\"<one@example.invalid>\\\",\\\"date\\\":\\\"2026-12-01T00:00:00Z\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\")"]}]}]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file provider-config)
    (store/save-state! backfill-file
                       {:collection-id "synthetic-collection"
                        :fingerprint (cli/provider-fingerprint provider-config)
                        :cursors {cursor-key (assoc (backfill/initial-cursor) :complete? true :phase :incremental)}})
    (cli/main! {:command :fetch :config config-file})
    (let [cursor (get-in (store/read-state! backfill-file) [:cursors cursor-key])]
      (is (nil? (:incremental-last-message-id cursor)))
      (is (= "2" (:next-page cursor)))
      (is (true? (:page-complete? cursor))))
    (cli/main! {:command :fetch :config config-file})
    (is (= "<one@example.invalid>"
           (get-in (store/read-state! backfill-file) [:cursors cursor-key :incremental-last-message-id])))
    (is (nil? (get-in (store/read-state! backfill-file) [:cursors cursor-key :next-page])))))

(deftest incremental-unfinished-page-without-rfc-evidence-resumes-after-its-last-envelope-test
  (let [workspace (fixture/workspace! "follow-up-incremental-anchor-gap-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        backfill-file (str workspace "/backfill.edn")
        cursor-key [:command-test "All Mail"]
        prior-cursor (assoc (backfill/initial-cursor) :complete? true :phase :incremental)
        provider-config {:own-addresses ["owner@example.invalid"]
                         :providers [{:id :command-test :type :command :mailbox "All Mail"
                                      :max-envelopes 1
                                      :search-command ["bb" "-e"
                                                       "(println \"{\\\"envelopes\\\":[{\\\"id\\\":\\\"one\\\"},{\\\"id\\\":\\\"two\\\"}],\\\"nextPage\\\":null}\")"
                                                       "{page}"]
                                      :read-command ["bb" "-e"
                                                     "(let [id (first *command-line-args*)] (println (str \"{\\\"id\\\":\\\"\" id \"\\\",\\\"messageId\\\":\\\" \\\",\\\"date\\\":\\\"2026-12-01T00:00:00Z\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\")))"
                                                     "{message-id}"]}]}]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file state-file
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file provider-config)
    (store/save-state! backfill-file
                       {:collection-id "synthetic-collection"
                        :fingerprint (cli/provider-fingerprint provider-config)
                        :cursors {cursor-key prior-cursor}})
    (cli/main! {:command :fetch :config config-file})
    (is (= {:incremental-continuation-envelope-id "one" :page-complete? false}
           (select-keys (get-in (store/read-state! backfill-file) [:cursors cursor-key])
                        [:incremental-continuation-envelope-id :page-complete? :next-page])))
    (is (= ["pagination cap reached"]
           (mapv :error (get-in (store/read-state! state-file) [:coverage :errors]))))
    (cli/main! {:command :fetch :config config-file})
    (is (= ["one" "two"]
           (mapv :envelope-id (store/read-messages! (str workspace "/messages/synthetic-collection")))))
    (is (= {} (select-keys (get-in (store/read-state! backfill-file) [:cursors cursor-key])
                           [:incremental-continuation-envelope-id :page-complete? :next-page])))
    (is (empty? (get-in (store/read-state! state-file) [:coverage :errors])))))

(deftest incremental-checkpoints-use-current-provider-page-metadata-test
  (let [workspace (fixture/workspace! "follow-up-provider-metadata-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        key-a [:provider-a "A"]
        key-b [:provider-b "B"]
        provider-config {:own-addresses ["owner@example.invalid"]
                         :providers [{:id :provider-a :type :command :mailbox "A" :max-pages 1
                                      :search-command ["bb" "-e" "(println \"{\\\"envelopes\\\":[],\\\"nextPage\\\":\\\"a2\\\"}\")" "{page}"]
                                      :read-command ["bb" "-e" "(println \"null\")"]}
                                     {:id :provider-b :type :command :mailbox "B" :max-pages 1 :max-envelopes 1
                                      :search-command ["bb" "-e" "(println \"{\\\"envelopes\\\":[{\\\"id\\\":\\\"b-one\\\",\\\"messageId\\\":\\\"<b-one@example.invalid>\\\"},{\\\"id\\\":\\\"b-two\\\",\\\"messageId\\\":\\\"<b-two@example.invalid>\\\"}],\\\"nextPage\\\":\\\"b2\\\"}\")" "{page}"]
                                      :read-command ["bb" "-e"
                                                     "(let [id (first *command-line-args*)] (println (str \"{\\\"id\\\":\\\"\" id \"\\\",\\\"messageId\\\":\\\"<\" id \"@example.invalid>\\\",\\\"date\\\":\\\"2026-12-01T00:00:00Z\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\")))"
                                                     "{message-id}"]}]}]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file provider-config)
    (store/save-state! backfill-file
                       {:collection-id "synthetic-collection"
                        :fingerprint (cli/provider-fingerprint provider-config)
                        :cursors {key-a (assoc (backfill/initial-cursor) :complete? true :phase :incremental)
                                  key-b (assoc (backfill/initial-cursor) :complete? true :phase :incremental)}})
    (cli/main! {:command :fetch :config config-file})
    (let [cursors (:cursors (store/read-state! backfill-file))]
      (is (= {:next-page "a2" :page-complete? true}
             (select-keys (get cursors key-a) [:next-page :page-complete?])))
      (is (= {:incremental-continuation-message-id "<b-one@example.invalid>"
              :incremental-continuation-envelope-id "b-one"
              :page-complete? false}
             (select-keys (get cursors key-b) [:next-page :page-complete?
                                               :incremental-continuation-message-id
                                               :incremental-continuation-envelope-id]))))))

(deftest incremental-overflow-checkpoints-newest-and-overlap-expiry-is-visible-test
  (let [workspace (fixture/workspace! "follow-up-incremental-resume-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        backfill-file (str workspace "/backfill.edn")
        search-file (str workspace "/search.json")
        collection-id "synthetic-collection"
        cursor-key [:command-test "All Mail"]
        envelope (fn [id]
                   {:id id :messageId (str "<" id "@example.invalid>")
                    :date (str "2026-12-" (if (= "old" id) "01" "10") "T00:00:00Z")})
        write-pages!
        (fn [pages]
          (doseq [[page-index ids] (map-indexed vector pages)]
            (let [page-number (inc page-index)
                  next-page (when (< page-number (count pages)) (str (inc page-number)))]
              (spit (str search-file page-number ".json")
                    (json/write-str {:envelopes (mapv envelope ids) :nextPage next-page})))))]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file state-file
                               :backfill-file backfill-file
                               :incremental-overlap-days 30}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                  :providers [{:id :command-test :type :command :mailbox "All Mail"
                                               :max-envelopes 2
                                               :max-pages 1
                                               :search-command ["bb" "-e"
                                                                (str "(println (slurp (str " (pr-str search-file)
                                                                     " (first *command-line-args*) \".json\")))")
                                                                "{page}"]
                                               :read-command ["bb" "-e"
                                                              "(let [id (first *command-line-args*)] (println (str \"{\\\"id\\\":\\\"\" id \"\\\",\\\"messageId\\\":\\\"<\" id \"@example.invalid>\\\",\\\"date\\\":\\\"2026-12-10T00:00:00Z\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\")))"
                                                              "{message-id}"]}]})
    (store/save-state! backfill-file
                       {:collection-id collection-id
                        :fingerprint (cli/provider-fingerprint (fixture/mail-identity config-file))
                        :cursors {cursor-key (assoc (backfill/initial-cursor)
                                                    :complete? true :phase :incremental
                                                    :incremental-last-message-id "<anchor@example.invalid>")}})
    (store/save-state! state-file
                       {:coverage {:complete? true :errors [] :pending-providers []
                                   :collection-id collection-id :consumed? false}})
    (write-pages! [["new-two" "new-one"] ["anchor" "older"]])
    (cli/main! {:command :fetch :config config-file})
    (is (some #(str/includes? (:error %) "pagination cap reached")
              (get-in (store/read-state! state-file) [:coverage :errors])))
    (is (= "<anchor@example.invalid>"
           (get-in (store/read-state! backfill-file)
                   [:cursors cursor-key :incremental-last-message-id])))
    (is (= "<new-one@example.invalid>"
           (get-in (store/read-state! backfill-file)
                   [:cursors cursor-key :incremental-continuation-message-id])))
    (spit (str search-file "2.json")
          (json/write-str {:envelopes (mapv envelope ["new-three" "old"])}))
    (cli/main! {:command :fetch :config config-file})
    (is (some #(str/includes? (:error %) "Incremental cursor not found within overlap")
              (get-in (store/read-state! state-file) [:coverage :errors])))
    (is (= "<anchor@example.invalid>"
           (get-in (store/read-state! backfill-file)
                   [:cursors cursor-key :incremental-last-message-id])))
    (is (= "<new-one@example.invalid>"
           (get-in (store/read-state! backfill-file)
                   [:cursors cursor-key :incremental-continuation-message-id])))))

(deftest capped-page-with-failed-read-preserves-retry-position-and-eventually-succeeds-test
  (let [workspace (fixture/workspace! "follow-up-cap-read-retry-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        backfill-file (str workspace "/backfill.edn")
        read-repaired-file (str workspace "/read-repaired")
        collection-id "synthetic-collection"
        cursor-key [:command-test "All Mail"]
        envelope (fn [id] {:id id :messageId (str "<" id "@example.invalid>")})
        provider-config {:own-addresses ["owner@example.invalid"]
                         :providers [{:id :command-test :type :command :mailbox "All Mail"
                                      :max-envelopes 2
                                      :search-command ["bb" "-e"
                                                       (str "(println (if (= \"1\" (first *command-line-args*)) "
                                                            (pr-str (json/write-str {:envelopes [(envelope "bad") (envelope "good")] :nextPage "2"}))
                                                            " "
                                                            (pr-str (json/write-str {:envelopes [(envelope "anchor")]}))
                                                            "))")
                                                       "{page}"]
                                      :read-command ["bb" "-e"
                                                     (str "(let [id (first *command-line-args*)] "
                                                          "(when (and (= id \"bad\") (not (.exists (java.io.File. " (pr-str read-repaired-file) ")))) "
                                                          "(throw (ex-info \"read failed\" {}))) "
                                                          "(println (str \"{\\\"id\\\":\\\"\" id \"\\\",\\\"messageId\\\":\\\"<\" id \"@example.invalid>\\\",\\\"date\\\":\\\"2026-12-10T00:00:00Z\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\")))")
                                                     "{message-id}"]}]}]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file state-file
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file provider-config)
    (store/save-state! backfill-file
                       {:collection-id collection-id
                        :fingerprint (cli/provider-fingerprint provider-config)
                        :cursors {cursor-key (assoc (backfill/initial-cursor)
                                                    :complete? true :phase :incremental
                                                    :incremental-last-message-id "<anchor@example.invalid>")}})
    (cli/main! {:command :fetch :config config-file})
    (let [cursor (get-in (store/read-state! backfill-file) [:cursors cursor-key])]
      (is (= "<anchor@example.invalid>" (:incremental-last-message-id cursor)))
      (is (nil? (:incremental-continuation-message-id cursor))))
    (spit read-repaired-file "ready")
    (cli/main! {:command :fetch :config config-file})
    (cli/main! {:command :fetch :config config-file})
    (let [cursor (get-in (store/read-state! backfill-file) [:cursors cursor-key])]
      (is (= 2 (count (store/read-messages! (str workspace "/messages/" collection-id)))))
      (is (= "<bad@example.invalid>" (:incremental-last-message-id cursor)))
      (is (nil? (:incremental-continuation-message-id cursor)))
      (is (empty? (get-in (store/read-state! state-file) [:coverage :errors]))))))

(deftest provider-fingerprint-identifies-mailboxes-without-their-reader-type-test
  (let [mail-identity (fn [provider-type]
                        {:providers [{:id :proton :type provider-type :mailbox "All Mail"}
                                     {:id :gmail :type provider-type :mailbox "[Gmail]/All Mail"}]
                         :query-terms []
                         :own-addresses [" Owner@Example.invalid " "second@example.invalid"]})]
    (is (= (cli/provider-fingerprint (mail-identity :command))
           (cli/provider-fingerprint (mail-identity :himalaya))
           (cli/provider-fingerprint (update (mail-identity nil) :providers
                                             (partial mapv #(dissoc % :type))))))
    (is (not= (cli/provider-fingerprint (mail-identity :himalaya))
              (cli/legacy-provider-fingerprint (mail-identity :himalaya))))
    (is (= "955d03215bede7f2330a7c89d9190e24abe5e93e93adb6cf5d8f6f361c0f37eb"
           (cli/legacy-provider-fingerprint (mail-identity :himalaya))))))

(deftest legacy-command-fingerprint-migrates-cursors-instead-of-restarting-test
  (let [workspace (fixture/workspace! "follow-up-cursor-migration-test")
        config-file (str workspace "/config.edn")
        backfill-file (str workspace "/backfill.edn")
        page-json (fn [ids next-page]
                    (json/write-str (cond-> {:envelopes (mapv (fn [id] {:id id :messageId (str "<" id "@example.invalid>")})
                                                              ids)}
                                      next-page (assoc :nextPage next-page))))
        read-command ["bb" "-e"
                      (str "(require '[clojure.data.json :as json]) (let [id (first *command-line-args*)] "
                           "(println (json/write-str {:id id :messageId (str \"<\" id \"@example.invalid>\") "
                           ":date \"2026-12-01T00:00:00Z\" :from {:email \"friend@example.invalid\"}})))")
                      "{message-id}"]
        provider-config {:own-addresses ["owner@example.invalid"]
                         :providers [{:id :incremental-test :type :command :mailbox "[Mail]/All Mail"
                                      :search-command ["bb" "-e" (str "(println " (pr-str (page-json ["new" "anchor"] nil)) ")")
                                                       "{page}"]
                                      :read-command read-command}
                                     {:id :backfill-test :type :command :mailbox "All Mail"
                                      :search-command ["bb" "-e"
                                                       (str "(println (if (= \"2\" (first *command-line-args*)) "
                                                            (pr-str (page-json ["second"] nil)) " "
                                                            (pr-str (page-json ["first"] "2")) "))")
                                                       "{page}"]
                                      :read-command read-command}]}
        legacy-fingerprint (cli/legacy-provider-fingerprint provider-config)
        stored {:version 1 :fingerprint legacy-fingerprint
                :collection-id (str "backfill-" legacy-fingerprint)
                :cursors {[:incremental-test "[Mail]/All Mail"]
                          (assoc (backfill/initial-cursor) :phase :incremental :complete? true :processed-count 1
                                 :last-message-id "<anchor@example.invalid>"
                                 :incremental-last-message-id "<anchor@example.invalid>")
                          [:backfill-test "All Mail"]
                          (assoc (backfill/initial-cursor) :processed-count 1
                                 :last-message-id "<first@example.invalid>" :next-page "2" :page-complete? true)}}]
    (spit config-file (pr-str {:locale-files []
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file backfill-file}))
    (fixture/configure-mail! config-file provider-config)
    (store/save-state! backfill-file stored)
    (cli/main! {:command :fetch :config config-file})
    (let [migrated (store/read-state! backfill-file)]
      (is (= (cli/provider-fingerprint provider-config) (:fingerprint migrated)))
      (is (= (:collection-id stored) (:collection-id migrated)))
      (is (= (get-in stored [:cursors [:incremental-test "[Mail]/All Mail"]])
             (get-in migrated [:cursors [:incremental-test "[Mail]/All Mail"]])))
      (is (= {:processed-count 2 :complete? true :last-message-id "<second@example.invalid>"}
             (select-keys (get-in migrated [:cursors [:backfill-test "All Mail"]])
                          [:processed-count :complete? :last-message-id]))))
    (cli/main! {:command :fetch :config config-file})
    (let [continued (store/read-state! backfill-file)]
      (is (= (:collection-id stored) (:collection-id continued)))
      (is (= "<new@example.invalid>"
             (get-in continued [:cursors [:incremental-test "[Mail]/All Mail"] :incremental-last-message-id])))
      (is (= ["second" "new" "first"]
             (mapv :envelope-id (store/read-messages! (str workspace "/messages/" (:collection-id stored)))))))))

(defn- scripted-mailbox
  "A synthetic command mailbox whose search prints the page named by its page token."
  [workspace provider-id pages]
  (doseq [[token payload] pages]
    (spit (str workspace "/" (name provider-id) "-page-" token ".json") (json/write-str payload)))
  {:id provider-id :type :command :mailbox "All Mail"
   :search-command ["bb" "-e"
                    (str "(spit " (pr-str (str workspace "/" (name provider-id) "-queries.log"))
                         " (str (first *command-line-args*) \" \" (second *command-line-args*) \"\\n\") :append true) "
                         "(let [f (str " (pr-str (str workspace "/" (name provider-id) "-page-"))
                         " (first *command-line-args*) \".json\")] "
                         "(cond (.exists (java.io.File. f)) (println (slurp f)) "
                         "(= \"refused\" (first *command-line-args*)) "
                         "(do (binding [*out* *err*] (println \"invalid page token\")) (System/exit 4)) "
                         ":else (do (binding [*out* *err*] (println \"connection reset by peer\")) (System/exit 3))))")
                    "{page}" "{query}"]
   :read-command ["bb" "-e"
                  (str "(require '[clojure.data.json :as json]) (let [id (first *command-line-args*)] "
                       "(if (.exists (java.io.File. (str " (pr-str (str workspace "/" (name provider-id) "-unreadable-"))
                       " id))) (do (binding [*out* *err*] (println \"read failed\")) (System/exit 1)) "
                       "(println (json/write-str (merge (cond (empty? (str id)) {} "
                       "(.startsWith (str id) \"<\") {:messageId id} "
                       "(.startsWith (str id) \"bare-\") {:id id} "
                       ":else {:id id :messageId (str \"<\" id \"@example.invalid>\")}) "
                       "{:date \"2026-12-01T00:00:00Z\" :from {:email \"friend@example.invalid\"}})))))")
                  "{message-id}"]})

(defn- rfc-only-envelopes
  "Synthetic search envelopes with RFC Message-IDs and no provider envelope IDs."
  [& names]
  (mapv (fn [name] {:messageId (str "<" name "@example.invalid>")}) names))

(def ^:private id-less-envelope
  "A synthetic search envelope with neither a provider envelope ID nor an RFC Message-ID."
  {:subject "Synthetic"})

(defn- unreadable!
  "Make one scripted envelope's read fail until the marker is removed; answer the marker."
  [workspace provider-id envelope-id]
  (doto (java.io.File. (str workspace "/" (name provider-id) "-unreadable-" envelope-id))
    (spit "")))

(defn- envelopes
  "Synthetic search envelopes with RFC Message-IDs derived from their IDs."
  [& ids]
  (mapv (fn [id] {:id id :messageId (str "<" id "@example.invalid>")}) ids))

(deftest backfill-outage-on-a-stored-page-token-keeps-the-cursor-test
  (let [workspace (fixture/workspace! "follow-up-backfill-outage-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        backfill-file (str workspace "/backfill.edn")
        cursor-key [:archive "All Mail"]
        provider-config {:own-addresses ["owner@example.invalid"]
                         :providers [(scripted-mailbox workspace :archive {"1" {:envelopes (envelopes "one")}})]}
        cursor (assoc (backfill/initial-cursor) :processed-count 4
                      :last-message-id "<four@example.invalid>" :next-page "5" :page-complete? true)]
    (spit config-file (pr-str {:locale-files [] :messages-dir (str workspace "/messages")
                               :state-file state-file :backfill-file backfill-file}))
    (fixture/configure-mail! config-file provider-config)
    (store/save-state! backfill-file {:collection-id "synthetic-collection"
                                      :fingerprint (cli/provider-fingerprint provider-config)
                                      :cursors {cursor-key cursor}})
    (cli/main! {:command :backfill :config config-file})
    (is (= cursor (get-in (store/read-state! backfill-file) [:cursors cursor-key])))
    (is (= [[:archive :search :search-failed]]
           (mapv (juxt :provider :phase :gap) (get-in (store/read-state! state-file) [:coverage :errors]))))))

(deftest backfill-anchor-missing-from-its-page-restarts-at-page-one-test
  (let [workspace (fixture/workspace! "follow-up-backfill-anchor-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        backfill-file (str workspace "/backfill.edn")
        cursor-key [:archive "All Mail"]
        provider-config {:own-addresses ["owner@example.invalid"]
                         :providers [(scripted-mailbox workspace :archive
                                                       {"1" {:envelopes (envelopes "one" "two") :nextPage "2"}
                                                        "2" {:envelopes (envelopes "three")}})]}]
    (spit config-file (pr-str {:locale-files [] :messages-dir (str workspace "/messages")
                               :state-file state-file :backfill-file backfill-file}))
    (fixture/configure-mail! config-file provider-config)
    (store/save-state! backfill-file {:collection-id "synthetic-collection"
                                      :fingerprint (cli/provider-fingerprint provider-config)
                                      :cursors {cursor-key (assoc (backfill/initial-cursor) :processed-count 2
                                                                  :last-message-id "<deleted@example.invalid>"
                                                                  :next-page "2" :page-complete? false)}})
    (cli/main! {:command :backfill :config config-file})
    (is (= (backfill/initial-cursor) (get-in (store/read-state! backfill-file) [:cursors cursor-key])))
    (is (some #(= "Backfill anchor missing; restarting at page one" (:error %))
              (get-in (store/read-state! state-file) [:coverage :errors])))
    (cli/main! {:command :backfill :config config-file})
    (is (= {:complete? true :processed-count 3 :last-message-id "<three@example.invalid>"}
           (select-keys (get-in (store/read-state! backfill-file) [:cursors cursor-key])
                        [:complete? :processed-count :last-message-id])))
    (is (= ["three" "one" "two"]
           (mapv :envelope-id (store/read-messages! (str workspace "/messages/synthetic-collection")))))))

(deftest incremental-continuation-missing-from-its-page-restarts-the-pass-test
  (let [workspace (fixture/workspace! "follow-up-incremental-anchor-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        backfill-file (str workspace "/backfill.edn")
        cursor-key [:archive "All Mail"]
        provider-config {:own-addresses ["owner@example.invalid"]
                         :providers [(scripted-mailbox workspace :archive
                                                       {"1" {:envelopes (envelopes "newest" "newer" "anchor")}})]}
        cursor (assoc (backfill/initial-cursor) :complete? true :phase :incremental
                      :incremental-last-message-id "<anchor@example.invalid>"
                      :incremental-pending-message-id "<newer@example.invalid>"
                      :incremental-pending-sent-at "2026-12-01T00:00:00Z"
                      :incremental-continuation-message-id "<vanished@example.invalid>"
                      :incremental-continuation-sent-at "2026-12-01T00:00:00Z")]
    (spit config-file (pr-str {:locale-files [] :messages-dir (str workspace "/messages")
                               :state-file state-file :backfill-file backfill-file}))
    (fixture/configure-mail! config-file provider-config)
    (store/save-state! backfill-file {:collection-id "synthetic-collection"
                                      :fingerprint (cli/provider-fingerprint provider-config)
                                      :cursors {cursor-key cursor}})
    (cli/main! {:command :fetch :config config-file})
    (is (= (backfill/restart-incremental-pass cursor)
           (get-in (store/read-state! backfill-file) [:cursors cursor-key])))
    (is (nil? (get-in (store/read-state! backfill-file) [:cursors cursor-key :incremental-pending-message-id])))
    (is (some #(= :resume-anchor-missing (:gap %))
              (get-in (store/read-state! state-file) [:coverage :errors])))
    (cli/main! {:command :fetch :config config-file})
    (is (= "<newest@example.invalid>"
           (get-in (store/read-state! backfill-file) [:cursors cursor-key :incremental-last-message-id])))
    (is (empty? (get-in (store/read-state! state-file) [:coverage :errors])))))

(defn- staged-mcp-collection!
  "Fetch a collection awaiting one MCP provider and stage its file; answer the paths."
  [prefix]
  (let [workspace (fixture/workspace! prefix)
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        staged-file (str workspace "/gmail.staged.json")]
    (spit config-file (pr-str {:locale-files [] :messages-dir (str workspace "/messages")
                               :state-file state-file}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                          :providers [{:id :gmail :type :mcp :mailbox "All Mail"}]})
    (cli/main! {:command :fetch :config config-file})
    (fixture/staged-file! staged-file {:pages [{:envelopes []}] :reads []})
    {:config-file config-file :staged-file staged-file
     :collection-id (get-in (store/read-state! state-file) [:coverage :collection-id])}))

(defn- stage-failure
  "Run :stage while deleting the staged file fails, and answer the thrown failure."
  [options deletion-failure]
  (with-redefs [cli/delete-staged-file! (fn [_] (throw deletion-failure))]
    (try
      (cli/main! (assoc options :command :stage :provider-id :gmail))
      nil
      (catch clojure.lang.ExceptionInfo failure failure))))

(deftest failed-staging-with-a-kept-staged-file-reports-both-failures-test
  (let [{:keys [config-file staged-file]} (staged-mcp-collection! "follow-up-stage-cleanup-test")
        deletion-failure (java.io.IOException. "synthetic deletion failure")
        failure (stage-failure {:config config-file :collection-id "stale-collection" :staged-file staged-file}
                               deletion-failure)]
    (is (= "Staged mail file kept after the command" (ex-message failure)))
    (is (= {:staged-file-kept true} (ex-data failure)))
    (is (= "Collection generation is stale or already consumed" (ex-message (ex-cause failure))))
    (is (= [deletion-failure] (vec (.getSuppressed failure))))))

(deftest kept-staged-file-after-a-successful-stage-is-the-cause-test
  (let [{:keys [config-file staged-file collection-id]} (staged-mcp-collection! "follow-up-stage-kept-test")
        deletion-failure (java.io.IOException. "synthetic deletion failure")
        failure (stage-failure {:config config-file :collection-id collection-id :staged-file staged-file}
                               deletion-failure)]
    (is (= "Staged mail file kept after the command" (ex-message failure)))
    (is (identical? deletion-failure (ex-cause failure)))
    (is (empty? (.getSuppressed failure)))
    (is (.exists (java.io.File. staged-file)))))

(deftest only-stage-owns-the-staged-file-test
  (let [{:keys [config-file staged-file]} (staged-mcp-collection! "follow-up-stage-ownership-test")]
    (cli/main! {:command :pending :config config-file :staged-file staged-file})
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Unknown command"
                          (cli/main! {:command :unknown :config config-file :staged-file staged-file})))
    (is (.exists (java.io.File. staged-file)))
    (is (thrown? Exception (cli/main! {:command :stage :config (str config-file ".missing")
                                       :provider-id :gmail :collection-id "any" :staged-file staged-file})))
    (is (false? (.exists (java.io.File. staged-file))))))

(deftest incremental-capped-page-resumes-after-an-envelope-without-rfc-id-test
  (let [workspace (fixture/workspace! "follow-up-incremental-envelope-resume-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        backfill-file (str workspace "/backfill.edn")
        cursor-key [:archive "All Mail"]
        mailbox (assoc (scripted-mailbox workspace :archive
                                         {"1" {:envelopes (envelopes "a" "b") :nextPage "2"}
                                          "2" {:envelopes (into [{:id "u"}] (envelopes "v" "anchor"))}})
                       :max-envelopes 3
                       :read-command ["bb" "-e"
                                      (str "(require '[clojure.data.json :as json]) (let [id (first *command-line-args*)] "
                                           "(println (json/write-str (cond-> {:id id :date \"2026-12-01T00:00:00Z\" "
                                           ":from {:email \"friend@example.invalid\"}} "
                                           "(not= id \"u\") (assoc :messageId (str \"<\" id \"@example.invalid>\"))))))")
                                      "{message-id}"])
        provider-config {:own-addresses ["owner@example.invalid"] :providers [mailbox]}]
    (spit config-file (pr-str {:locale-files [] :messages-dir (str workspace "/messages")
                               :state-file state-file :backfill-file backfill-file}))
    (fixture/configure-mail! config-file provider-config)
    (store/save-state! backfill-file {:collection-id "synthetic-collection"
                                      :fingerprint (cli/provider-fingerprint provider-config)
                                      :cursors {cursor-key (assoc (backfill/initial-cursor)
                                                                  :complete? true :phase :incremental
                                                                  :incremental-last-message-id "<anchor@example.invalid>")}})
    (cli/main! {:command :fetch :config config-file})
    (is (= {:next-page "2" :page-complete? false :incremental-continuation-envelope-id "u"}
           (select-keys (get-in (store/read-state! backfill-file) [:cursors cursor-key])
                        [:next-page :page-complete? :incremental-continuation-envelope-id])))
    (cli/main! {:command :fetch :config config-file})
    (is (empty? (get-in (store/read-state! state-file) [:coverage :errors])))
    (is (= ["a" "b" "u" "v"]
           (mapv :envelope-id (store/read-messages! (str workspace "/messages/synthetic-collection")))))
    (is (= "<a@example.invalid>"
           (get-in (store/read-state! backfill-file) [:cursors cursor-key :incremental-last-message-id])))))

(def ^:private empty-end-note
  "The coverage note of a backfill restarted because its stored page token found no mail."
  "Backfill page token past the end; restarting at page one once")

(defn- empty-end-mailbox!
  "A backfill workspace whose scripted mailbox serves the given pages; answer its paths."
  [prefix pages chunk-size]
  (let [workspace (fixture/workspace! prefix)
        config-file (str workspace "/config.edn")
        provider-config {:own-addresses ["owner@example.invalid"]
                         :providers [(scripted-mailbox workspace :archive pages)]}]
    (spit config-file (pr-str {:locale-files [] :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file (str workspace "/backfill.edn")
                               :backfill-chunk-size chunk-size}))
    (fixture/configure-mail! config-file provider-config)
    {:workspace workspace :config-file config-file :provider-config provider-config
     :state-file (str workspace "/follow-ups.edn") :backfill-file (str workspace "/backfill.edn")}))

(defn- backfill-run!
  "Run one backfill chunk and answer the archive cursor and the coverage error texts."
  [{:keys [config-file state-file backfill-file]}]
  (cli/main! {:command :backfill :config config-file})
  {:cursor (get-in (store/read-state! backfill-file) [:cursors [:archive "All Mail"]])
   :errors (mapv :error (get-in (store/read-state! state-file) [:coverage :errors]))})

(defn- staged-envelope-ids
  "The envelope IDs staged in the backfill collection, in staging order."
  [{:keys [workspace backfill-file]}]
  (mapv :envelope-id (store/read-messages! (str workspace "/messages/"
                                                (:collection-id (store/read-state! backfill-file))))))

(deftest past-the-end-token-restarts-backfill-and-finds-shifted-mail-test
  (let [{:keys [backfill-file provider-config] :as mailbox}
        (empty-end-mailbox! "follow-up-empty-end-shift-test"
                            {"1" {:envelopes (envelopes "one" "two") :nextPage "2"}
                             "2" {:envelopes (envelopes "three" "shifted")}
                             "3" {:envelopes []}}
                            200)]
    (store/save-state! backfill-file {:collection-id "synthetic-collection"
                                      :fingerprint (cli/provider-fingerprint provider-config)
                                      :cursors {[:archive "All Mail"]
                                                (assoc (backfill/initial-cursor) :processed-count 4
                                                       :last-message-id "<four@example.invalid>"
                                                       :next-page "3" :page-complete? true)}})
    (is (= {:cursor (assoc (backfill/initial-cursor) :restarted-after-empty-end? true)
            :errors [empty-end-note]}
           (backfill-run! mailbox)))
    (let [{:keys [cursor errors]} (backfill-run! mailbox)]
      (is (= {:complete? true :processed-count 4 :last-message-id "<shifted@example.invalid>"}
             (select-keys cursor [:complete? :processed-count :last-message-id :restarted-after-empty-end?])))
      (is (= [] errors)))
    (is (= ["one" "two" "three" "shifted"] (staged-envelope-ids mailbox)))))

(deftest chunk-ending-on-the-last-full-page-completes-on-the-next-run-test
  (let [mailbox (empty-end-mailbox! "follow-up-empty-end-boundary-test"
                                    {"1" {:envelopes (envelopes "one" "two") :nextPage "2"}
                                     "2" {:envelopes []}}
                                    2)
        runs (vec (repeatedly 3 #(backfill-run! mailbox)))]
    (is (= [{:resume-envelope-id "two" :complete? false} {:complete? true} {:complete? true}]
           (mapv #(select-keys (:cursor %)
                               [:resume-envelope-id :next-page :restarted-after-empty-end? :complete?])
                 runs)))
    (is (= [[] [] []] (mapv :errors runs)))
    (is (= ["one" "two"] (staged-envelope-ids mailbox)))))

(deftest empty-page-after-an-in-page-anchor-restarts-once-like-a-past-the-end-token-test
  (let [{:keys [backfill-file provider-config] :as mailbox}
        (empty-end-mailbox! "follow-up-empty-end-anchor-test" {"2" {:envelopes []}} 200)
        save-cursor! (fn [cursor]
                       (store/save-state! backfill-file {:collection-id "synthetic-collection"
                                                         :fingerprint (cli/provider-fingerprint provider-config)
                                                         :cursors {[:archive "All Mail"] cursor}}))
        resumed (assoc (backfill/initial-cursor) :processed-count 2
                       :last-message-id "<two@example.invalid>" :next-page "2" :page-complete? false)]
    (save-cursor! resumed)
    (is (= {:cursor (assoc (backfill/initial-cursor) :restarted-after-empty-end? true)
            :errors [empty-end-note]}
           (backfill-run! mailbox)))
    (save-cursor! (assoc resumed :restarted-after-empty-end? true))
    (let [{:keys [cursor errors]} (backfill-run! mailbox)]
      (is (= {:complete? true :processed-count 2 :last-message-id "<two@example.invalid>"}
             (select-keys cursor [:complete? :processed-count :last-message-id :restarted-after-empty-end?])))
      (is (= [] errors)))))

(deftest empty-end-restart-survives-refused-token-and-anchor-loss-resets-test
  (let [{:keys [backfill-file provider-config] :as mailbox}
        (empty-end-mailbox! "follow-up-empty-end-reset-test"
                            {"1" {:envelopes (envelopes "one" "two") :nextPage "2"}
                             "2" {:envelopes []}}
                            2)
        save-cursor! (fn [cursor]
                       (store/save-state! backfill-file {:collection-id "synthetic-collection"
                                                         :fingerprint (cli/provider-fingerprint provider-config)
                                                         :cursors {[:archive "All Mail"] cursor}}))
        restarted (assoc (backfill/initial-cursor) :restarted-after-empty-end? true)]
    (save-cursor! (assoc restarted :processed-count 2 :next-page "refused" :page-complete? true))
    (let [refused (backfill-run! mailbox)]
      (is (= restarted (:cursor refused)))
      (is (some #{"Provider page token failed; falling back to page one"} (:errors refused))))
    (save-cursor! (assoc restarted :processed-count 1 :next-page "1" :page-complete? false
                         :last-message-id "<gone@example.invalid>"))
    (let [anchor-lost (backfill-run! mailbox)]
      (is (= restarted (:cursor anchor-lost)))
      (is (some #{"Backfill anchor missing; restarting at page one"} (:errors anchor-lost))))
    (let [runs (vec (repeatedly 3 #(backfill-run! mailbox)))]
      (is (= [false true true] (mapv (comp :complete? :cursor) runs)))
      (is (not-any? #(some #{empty-end-note} (:errors %)) runs)))))

(deftest scan-accepts-legacy-coverage-only-for-the-adopted-collection-test
  (let [workspace (fixture/workspace! "follow-up-legacy-coverage-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        backfill-file (str workspace "/backfill.edn")
        provider-config {:own-addresses ["owner@example.invalid"]
                         :providers [(scripted-mailbox workspace :archive {"1" {:envelopes []}})]}
        _ (spit config-file (pr-str {:locale-files [] :messages-dir (str workspace "/messages")
                                     :state-file state-file :backfill-file backfill-file}))
        _ (fixture/configure-mail! config-file provider-config)
        legacy (cli/legacy-provider-fingerprint (fixture/mail-identity config-file))
        collection-id (str "backfill-" legacy)
        scan-with-coverage! (fn [coverage-fingerprint coverage-collection]
                              (store/save-state! backfill-file
                                                 {:version 1 :fingerprint legacy :collection-id collection-id
                                                  :cursors {[:archive "All Mail"]
                                                            (assoc (backfill/initial-cursor)
                                                                   :phase :incremental :complete? true)}})
                              (store/save-state! state-file
                                                 {:coverage {:complete? true :errors [] :pending-providers []
                                                             :provider-fingerprint coverage-fingerprint
                                                             :collection-id coverage-collection :consumed? false
                                                             :fetched-at "2026-12-01T00:00:00Z"}})
                              (try
                                (with-out-str (cli/main! {:command :scan :config config-file
                                                          :at "2026-12-14T08:00:00Z"}))
                                ::scanned
                                (catch clojure.lang.ExceptionInfo failure (ex-message failure))))
        configuration-changed "Provider configuration changed; fetch a new collection before scan"]
    (is (= ::scanned (scan-with-coverage! legacy collection-id)))
    (is (= configuration-changed (scan-with-coverage! legacy "another-collection")))
    (is (= configuration-changed (scan-with-coverage! "unrelated-fingerprint" collection-id)))))

(deftest unreadable-staged-file-keeps-the-provider-pending-for-a-corrected-file-test
  (let [{:keys [config-file staged-file collection-id]} (staged-mcp-collection! "follow-up-stage-retry-test")
        state-file (str (.getParent (java.io.File. config-file)) "/follow-ups.edn")
        stage! #(with-out-str (cli/main! {:command :stage :config config-file :provider-id :gmail
                                          :collection-id collection-id :staged-file staged-file}))
        message {:id "1" :messageId "<one@example.invalid>" :date "2026-12-01T00:00:00Z"
                 :from {:email "friend@example.invalid"} :text "Could you answer?"}]
    (spit staged-file "{not json")
    (stage!)
    (let [coverage (:coverage (store/read-state! state-file))]
      (is (= [:gmail] (:pending-providers coverage)))
      (is (false? (:complete? coverage)))
      (is (= [[:gmail :search-failed]] (mapv (juxt :provider :gap) (:errors coverage)))))
    (is (false? (.exists (java.io.File. staged-file))))
    (fixture/staged-file! staged-file {:pages [{:envelopes [(select-keys message [:id :messageId])]}]
                                       :reads [message]})
    (stage!)
    (is (= {:pending-providers [] :complete? true :errors []}
           (select-keys (:coverage (store/read-state! state-file)) [:pending-providers :complete? :errors])))
    (is (= ["<one@example.invalid>"]
           (mapv :message-id (store/read-messages! (str (.getParent (java.io.File. config-file))
                                                        "/messages/" collection-id)))))))

(deftest valid-empty-staged-file-resolves-the-provider-test
  (let [{:keys [config-file staged-file collection-id]} (staged-mcp-collection! "follow-up-stage-empty-test")]
    (with-out-str (cli/main! {:command :stage :config config-file :provider-id :gmail
                              :collection-id collection-id :staged-file staged-file}))
    (is (= {:pending-providers [] :complete? true :errors []}
           (select-keys (:coverage (store/read-state! (str (.getParent (java.io.File. config-file))
                                                           "/follow-ups.edn")))
                        [:pending-providers :complete? :errors])))))

(deftest backfill-skips-an-undecodable-envelope-with-a-visible-note-test
  (let [{:keys [state-file] :as mailbox}
        (empty-end-mailbox! "follow-up-undecodable-backfill-test"
                            {"1" {:envelopes (envelopes "one" "two") :errors [{:id "undecodable"}] :nextPage "2"}
                             "2" {:envelopes (envelopes "three")}}
                            200)
        run (atom nil)
        printed (with-out-str (reset! run (backfill-run! mailbox)))
        note {:provider :archive :note "Undecodable envelopes skipped" :count 1}]
    (is (= {:complete? true :processed-count 3 :last-message-id "<three@example.invalid>"}
           (select-keys (:cursor @run) [:complete? :processed-count :last-message-id])))
    (is (= [] (:errors @run)))
    (is (= ["one" "two" "three"] (staged-envelope-ids mailbox)))
    (is (= [note] (:notes (read-string printed))))
    (is (not (str/includes? printed "undecodable\"")))
    (is (= {:complete? false :errors [] :notes [note]}
           (select-keys (:coverage (store/read-state! state-file)) [:complete? :errors :notes])))))

(deftest incremental-fetch-skips-an-undecodable-envelope-with-a-visible-note-test
  (let [{:keys [state-file backfill-file config-file provider-config]}
        (empty-end-mailbox! "follow-up-undecodable-incremental-test"
                            {"1" {:envelopes (envelopes "new" "anchor") :errors [{:id "undecodable"}]}}
                            200)
        cursor-key [:archive "All Mail"]
        note {:provider :archive :note "Undecodable envelopes skipped" :count 1}]
    (store/save-state! backfill-file {:collection-id "synthetic-collection"
                                      :fingerprint (cli/provider-fingerprint provider-config)
                                      :cursors {cursor-key (assoc (backfill/initial-cursor)
                                                                  :phase :incremental :complete? true
                                                                  :incremental-last-message-id "<anchor@example.invalid>")}})
    (let [printed (with-out-str (cli/main! {:command :fetch :config config-file}))]
      (is (= [note] (:notes (read-string printed))))
      (is (= [] (:errors (read-string printed)))))
    (is (= "<new@example.invalid>"
           (get-in (store/read-state! backfill-file) [:cursors cursor-key :incremental-last-message-id])))
    (is (= {:complete? false :errors [] :notes [note]}
           (select-keys (:coverage (store/read-state! state-file)) [:complete? :errors :notes])))))

(deftest partial-scan-drops-read-threads-and-carries-unread-candidates-test
  (let [{:keys [state-file config-file] :as mailbox}
        (empty-end-mailbox! "follow-up-partial-scan-test"
                            {"1" {:envelopes (envelopes "quiet" "later") :nextPage "2"}
                             "2" {:envelopes (envelopes "unread")}}
                            2)
        _ (backfill-run! mailbox)
        fingerprint (get-in (store/read-state! state-file) [:coverage :provider-fingerprint])
        earlier (report/record-follow-ups {:coverage {:complete? true :provider-fingerprint fingerprint}}
                                          [{:thread-id "<quiet@example.invalid>" :subject "Read since"
                                            :latest-evidence [:rfc "<quiet@example.invalid>"]}
                                           {:thread-id "<unread@example.invalid>" :subject "Not read yet"
                                            :latest-evidence [:rfc "<unread@example.invalid>"]}]
                                          "2026-12-14T08:00:00Z")
        _ (store/save-state! state-file (merge (store/read-state! state-file)
                                               (select-keys earlier [:pending :threads])))
        _ (with-out-str (cli/main! {:command :scan :config config-file :at "2026-12-15T08:00:00Z"}))
        follow-up (get-in (store/read-state! state-file) [:pending :follow-up])]
    (is (true? (:partial-history? follow-up)))
    (is (= [["Not read yet" true]] (mapv (juxt :subject :carried-over?) (:candidates follow-up))))
    (is (= [{:provider :archive :processed-count 2 :complete? false}] (get-in follow-up [:coverage :backfill])))))

(defn- mixed-collection-with-a-skipped-envelope!
  "Fetch from a command mailbox that skips one envelope plus a pending MCP provider."
  [prefix]
  (let [workspace (fixture/workspace! prefix)
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")]
    (spit config-file (pr-str {:locale-files [] :messages-dir (str workspace "/messages")
                               :state-file state-file}))
    (fixture/configure-mail! config-file
                             {:own-addresses ["owner@example.invalid"]
                              :providers [(scripted-mailbox workspace :archive
                                                            {"1" {:envelopes (envelopes "one")
                                                                  :errors [{:id "undecodable"}]}})
                                          {:id :gmail :type :mcp :mailbox "All Mail"}]})
    (with-out-str (cli/main! {:command :fetch :config config-file}))
    {:workspace workspace :config-file config-file :state-file state-file
     :collection-id (get-in (store/read-state! state-file) [:coverage :collection-id])}))

(def ^:private skipped-note
  "The coverage note of the one envelope the command mailbox could not decode."
  {:provider :archive :note "Undecodable envelopes skipped" :count 1})

(deftest staging-the-last-mcp-provider-keeps-skip-notes-and-incomplete-coverage-test
  (let [{:keys [workspace config-file state-file collection-id]}
        (mixed-collection-with-a-skipped-envelope! "follow-up-stage-notes-test")
        staged-file (str workspace "/gmail.staged.json")]
    (fixture/staged-file! staged-file {:pages [{:envelopes []}] :reads []})
    (with-out-str (cli/main! {:command :stage :config config-file :provider-id :gmail
                              :collection-id collection-id :staged-file staged-file}))
    (is (= {:complete? false :errors [] :pending-providers [] :notes [skipped-note]}
           (select-keys (:coverage (store/read-state! state-file))
                        [:complete? :errors :pending-providers :notes])))))

(deftest recording-the-last-mcp-provider-keeps-skip-notes-and-incomplete-coverage-test
  (let [{:keys [config-file state-file collection-id]}
        (mixed-collection-with-a-skipped-envelope! "follow-up-record-notes-test")]
    (with-out-str (cli/main! {:command :record-coverage :config config-file :provider-id :gmail
                              :collection-id collection-id :errors []}))
    (is (= {:complete? false :errors [] :pending-providers [] :notes [skipped-note]}
           (select-keys (:coverage (store/read-state! state-file))
                        [:complete? :errors :pending-providers :notes])))))

(deftest skipped-envelope-survives-completion-until-it-is-read-test
  (let [{:keys [workspace state-file backfill-file config-file] :as mailbox}
        (empty-end-mailbox! "follow-up-skip-persist-test"
                            {"1" {:envelopes (envelopes "one") :errors [{:id "late"}] :nextPage "2"}
                             "2" {:envelopes (envelopes "two")}}
                            1)
        cursor-key [:archive "All Mail"]
        coverage #(select-keys (:coverage (store/read-state! state-file)) [:complete? :errors :notes])
        status #(-> (with-out-str (cli/main! {:command :backfill-status :config config-file}))
                    read-string :cursors vals first :skipped-envelope-count)
        [first-chunk last-chunk] (vec (repeatedly 2 #(backfill-run! mailbox)))]
    (is (= [false true] [(get-in first-chunk [:cursor :complete?]) (get-in last-chunk [:cursor :complete?])]))
    (is (= {:complete? false :errors [] :notes [skipped-note]} (coverage)))
    (is (= ["late"] (get-in (store/read-state! backfill-file) [:cursors cursor-key :skipped-envelope-ids])))
    (is (= 1 (status)))
    (spit (str workspace "/archive-page-1.json") (json/write-str {:envelopes (envelopes "late" "one")}))
    (with-out-str (cli/main! {:command :fetch :config config-file}))
    (is (= {:complete? true :errors [] :notes []} (coverage)))
    (is (nil? (get-in (store/read-state! backfill-file) [:cursors cursor-key :skipped-envelope-ids])))
    (is (nil? (status)))))

(deftest envelope-skipped-without-an-id-survives-completion-test
  (let [{:keys [state-file backfill-file config-file] :as mailbox}
        (empty-end-mailbox! "follow-up-idless-skip-test"
                            {"1" {:envelopes (envelopes "one") :errors [{:id nil :code "decode"}] :nextPage "2"}
                             "2" {:envelopes (envelopes "two")}}
                            1)
        _ (dotimes [_ 2] (backfill-run! mailbox))
        _ (with-out-str (cli/main! {:command :fetch :config config-file}))
        cursor (get-in (store/read-state! backfill-file) [:cursors [:archive "All Mail"]])]
    (is (= {:complete? true :skipped-unidentified-pages {:first-page 1} :skipped-unidentified-count 1}
           (select-keys cursor [:complete? :skipped-unidentified-count :skipped-unidentified-pages
                                :skipped-envelope-ids])))
    (is (= {:complete? false :errors [] :notes [skipped-note]}
           (select-keys (:coverage (store/read-state! state-file)) [:complete? :errors :notes])))
    (is (= 1 (-> (with-out-str (cli/main! {:command :backfill-status :config config-file}))
                 read-string :cursors vals first :skipped-envelope-count)))))

(deftest retried-chunks-count-an-id-less-skip-once-and-keep-it-test
  (let [{:keys [workspace state-file backfill-file] :as mailbox}
        (empty-end-mailbox! "follow-up-idless-retry-test"
                            {"1" {:envelopes (envelopes "one") :errors [{:id nil}] :nextPage "2"}}
                            200)
        cursor #(get-in (store/read-state! backfill-file) [:cursors [:archive "All Mail"]])
        notes #(get-in (store/read-state! state-file) [:coverage :notes])
        failed-runs (vec (repeatedly 2 #(backfill-run! mailbox)))]
    (is (= [0 0] (mapv #(get-in % [:cursor :processed-count]) failed-runs)))
    (is (= {:first-page 1} (:skipped-unidentified-pages (cursor))))
    (is (= [skipped-note] (notes)) "a failed attempt keeps its note")
    (spit (str workspace "/archive-page-2.json") (json/write-str {:envelopes (envelopes "two")}))
    (backfill-run! mailbox)
    (is (= [true 2 {:first-page 1}] ((juxt :complete? :processed-count :skipped-unidentified-pages) (cursor))))
    (is (= [skipped-note] (notes)))))

(defn- read-failures
  "The read failures a stored coverage reports, by provider and gap."
  [{:keys [state-file]}]
  (filterv #(= :message-unreadable (:gap %))
           (get-in (store/read-state! state-file) [:coverage :errors])))

(defn- stopped-read-notes
  "The stored coverage notes saying a pass stopped at a failed read."
  [{:keys [state-file]}]
  (filterv #(= "Read failed; the next run resumes at it" (:note %))
           (get-in (store/read-state! state-file) [:coverage :notes])))

(def ^:private archive-stop-note
  "The note of one archive read that stopped its pass."
  {:provider :archive :note "Read failed; the next run resumes at it" :count 1})

(deftest backfill-advances-up-to-the-first-failed-read-and-resumes-there-test
  (let [{:keys [workspace config-file state-file] :as mailbox}
        (empty-end-mailbox! "follow-up-partial-chunk-test"
                            {"1" {:envelopes (envelopes "one" "two" "three") :nextPage "2"}
                             "2" {:envelopes (envelopes "four" "five")}}
                            200)
        marker (unreadable! workspace :archive "three")
        stopped (backfill-run! mailbox)]
    (is (= {:processed-count 2 :last-message-id "<two@example.invalid>" :resume-envelope-id "two"
            :complete? false}
           (select-keys (:cursor stopped) [:processed-count :last-message-id :resume-envelope-id :complete?
                                           :next-page])))
    (is (= ["one" "two"] (staged-envelope-ids mailbox)) "nothing after the failed read is read")
    (is (= [] (read-failures mailbox)))
    (is (= [archive-stop-note] (stopped-read-notes mailbox)))
    (with-out-str (cli/main! {:command :scan :config config-file :at "2026-12-15T08:00:00Z"}))
    (is (true? (get-in (store/read-state! state-file) [:pending :follow-up :partial-history?]))
        "the history read so far refreshes the report")
    (.delete marker)
    (let [{:keys [cursor errors]} (backfill-run! mailbox)]
      (is (= {:processed-count 5 :complete? true} (select-keys cursor [:processed-count :complete?
                                                                        :resume-envelope-id])))
      (is (= [] errors)))
    (is (= [] (stopped-read-notes mailbox)))
    (is (= ["one" "two" "three" "four" "five"] (staged-envelope-ids mailbox)))))

(deftest backfill-stopped-on-a-page-s-first-read-resumes-at-that-page-test
  (let [{:keys [workspace] :as mailbox}
        (empty-end-mailbox! "follow-up-partial-page-test"
                            {"1" {:envelopes (envelopes "one" "two") :nextPage "2"}
                             "2" {:envelopes (envelopes "three" "four")}}
                            200)
        marker (unreadable! workspace :archive "three")
        {:keys [cursor]} (backfill-run! mailbox)]
    (is (= {:processed-count 2 :next-page "2" :page-complete? true}
           (select-keys cursor [:processed-count :next-page :page-complete? :resume-envelope-id])))
    (.delete marker)
    (is (= [true 4] ((juxt :complete? :processed-count) (:cursor (backfill-run! mailbox)))))
    (is (= ["one" "two" "three" "four"] (staged-envelope-ids mailbox)))))

(deftest backfill-whose-first-read-fails-advances-nothing-test
  (let [{:keys [workspace backfill-file] :as mailbox}
        (empty-end-mailbox! "follow-up-partial-none-test"
                            {"1" {:envelopes (envelopes "one" "two")}}
                            200)
        _ (unreadable! workspace :archive "one")
        before (backfill-run! mailbox)
        again (backfill-run! mailbox)]
    (is (= [0 0] (mapv #(get-in % [:cursor :processed-count]) [before again])))
    (is (= [1 2] (mapv #(get-in % [:cursor :stuck-read :runs]) [before again])) "only the stuck count moves")
    (is (= (dissoc (:cursor before) :stuck-read)
           (dissoc (get-in (store/read-state! backfill-file) [:cursors [:archive "All Mail"]]) :stuck-read)))
    (is (= [] (staged-envelope-ids mailbox)))
    (is (= [] (read-failures mailbox)))
    (is (= [archive-stop-note] (stopped-read-notes mailbox)))))

(deftest incremental-fetch-advances-up-to-the-first-failed-read-test
  (let [{:keys [workspace backfill-file config-file provider-config] :as mailbox}
        (empty-end-mailbox! "follow-up-partial-incremental-test"
                            {"1" {:envelopes (envelopes "newest" "newer" "anchor")}}
                            200)
        cursor-key [:archive "All Mail"]
        marker (unreadable! workspace :archive "newer")
        fetch! #(with-out-str (cli/main! {:command :fetch :config config-file}))
        cursor #(get-in (store/read-state! backfill-file) [:cursors cursor-key])]
    (store/save-state! backfill-file {:collection-id "synthetic-collection"
                                      :fingerprint (cli/provider-fingerprint provider-config)
                                      :cursors {cursor-key (assoc (backfill/initial-cursor)
                                                                  :phase :incremental :complete? true
                                                                  :incremental-last-message-id "<anchor@example.invalid>")}})
    (fetch!)
    (is (= {:incremental-last-message-id "<anchor@example.invalid>"
            :incremental-pending-message-id "<newest@example.invalid>"
            :incremental-continuation-envelope-id "newest"
            :page-complete? false}
           (select-keys (cursor) [:incremental-last-message-id :incremental-pending-message-id
                                  :incremental-continuation-envelope-id :page-complete?])))
    (is (= [] (read-failures mailbox)))
    (is (= [archive-stop-note] (stopped-read-notes mailbox)))
    (.delete marker)
    (fetch!)
    (is (= {:incremental-last-message-id "<newest@example.invalid>"}
           (select-keys (cursor) [:incremental-last-message-id :incremental-pending-message-id
                                  :incremental-continuation-envelope-id :page-complete?])))
    (is (= [] (read-failures mailbox)))
    (is (= [] (stopped-read-notes mailbox)))))

(deftest a-later-search-failure-still-blocks-a-stopped-chunk-and-the-report-test
  (let [{:keys [workspace config-file state-file backfill-file] :as mailbox}
        (empty-end-mailbox! "follow-up-stop-search-failure-test"
                            {"1" {:envelopes (envelopes "good" "bad") :nextPage "2"}}
                            200)
        _ (unreadable! workspace :archive "bad")
        earlier (report/record-follow-ups {} [{:thread-id "thread-earlier" :subject "Earlier question"}]
                                          "2026-12-14T08:00:00Z")
        _ (store/save-state! state-file (select-keys earlier [:pending :threads]))
        {:keys [cursor]} (backfill-run! mailbox)]
    (is (= 0 (:processed-count cursor)) "nothing advances past a failed search")
    (is (= (:cursor (backfill-run! mailbox))
           (get-in (store/read-state! backfill-file) [:cursors [:archive "All Mail"]])))
    (is (= [[:archive :search :search-failed]]
           (mapv (juxt :provider :phase :gap) (get-in (store/read-state! state-file) [:coverage :errors]))))
    (is (= [archive-stop-note] (stopped-read-notes mailbox)))
    (with-out-str (cli/main! {:command :scan :config config-file :at "2026-12-15T08:00:00Z"}))
    (let [follow-up (get-in (store/read-state! state-file) [:pending :follow-up])]
      (is (not (:partial-history? follow-up)) "the report does not refresh over a failed search")
      (is (= ["Earlier question"] (mapv :subject (:candidates follow-up)))))))

(defn- serve-pages!
  "Replace the scripted archive pages, as a mailbox changed between runs would list them."
  [workspace pages]
  (doseq [file (.listFiles (java.io.File. (str workspace)))
          :when (re-matches #"archive-page-.*\.json" (.getName file))]
    (.delete file))
  (doseq [[token payload] pages]
    (spit (str workspace "/archive-page-" token ".json") (json/write-str payload))))

(deftest a-page-top-stop-retries-exactly-the-failed-message-test
  (let [{:keys [workspace] :as mailbox}
        (empty-end-mailbox! "follow-up-page-top-retry-test"
                            {"1" {:envelopes (envelopes "a" "b") :nextPage "2"}
                             "2" {:envelopes (envelopes "f" "g")}}
                            200)
        marker (unreadable! workspace :archive "f")
        {stopped :cursor} (backfill-run! mailbox)]
    (is (= {:processed-count 2 :next-page "2" :page-complete? true :stopped-envelope-id "f"}
           (select-keys stopped [:processed-count :next-page :page-complete? :stopped-envelope-id])))
    (.delete marker)
    (let [{:keys [cursor errors]} (backfill-run! mailbox)]
      (is (= [true 4 nil] ((juxt :complete? :processed-count :stopped-envelope-id) cursor)))
      (is (= [] errors)))))

(deftest a-failed-message-moved-off-its-page-restarts-the-backfill-before-completion-test
  (let [{:keys [workspace] :as mailbox}
        (empty-end-mailbox! "follow-up-page-top-shift-test"
                            {"1" {:envelopes (envelopes "a" "b") :nextPage "2"}
                             "2" {:envelopes (envelopes "f" "g")}}
                            200)
        marker (unreadable! workspace :archive "f")]
    (backfill-run! mailbox)
    (.delete marker)
    (serve-pages! workspace {"1" {:envelopes (envelopes "b" "f") :nextPage "2"}
                             "2" {:envelopes (envelopes "g")}})
    (let [{:keys [cursor errors]} (backfill-run! mailbox)]
      (is (= [false 0] ((juxt :complete? :processed-count) cursor))
          "the backfill cannot complete while the failed message is unread")
      (is (= ["Retried message moved; restarting at page one"] errors)))
    (let [{:keys [cursor errors]} (backfill-run! mailbox)]
      (is (= [true 3] ((juxt :complete? :processed-count) cursor)))
      (is (= [] errors)))
    (is (= ["a" "b" "g" "f"] (staged-envelope-ids mailbox)) "f is read once the pass starts over")))

(deftest a-failed-incremental-message-moved-off-its-page-restarts-the-pass-test
  (let [{:keys [workspace backfill-file config-file provider-config] :as mailbox}
        (empty-end-mailbox! "follow-up-incremental-shift-test"
                            {"1" {:envelopes (envelopes "newest" "newer") :nextPage "2"}
                             "2" {:envelopes (envelopes "failed" "anchor")}}
                            200)
        cursor-key [:archive "All Mail"]
        marker (unreadable! workspace :archive "failed")
        fetch! #(with-out-str (cli/main! {:command :fetch :config config-file}))
        cursor #(get-in (store/read-state! backfill-file) [:cursors cursor-key])]
    (store/save-state! backfill-file {:collection-id "synthetic-collection"
                                      :fingerprint (cli/provider-fingerprint provider-config)
                                      :cursors {cursor-key (assoc (backfill/initial-cursor)
                                                                  :phase :incremental :complete? true
                                                                  :incremental-last-message-id "<anchor@example.invalid>")}})
    (fetch!)
    (is (= {:incremental-pending-message-id "<newest@example.invalid>" :next-page "2" :page-complete? true
            :stopped-envelope-id "failed"}
           (select-keys (cursor) [:incremental-pending-message-id :next-page :page-complete?
                                  :stopped-envelope-id])))
    (.delete marker)
    (serve-pages! workspace {"1" {:envelopes (envelopes "newest" "failed") :nextPage "2"}
                             "2" {:envelopes (envelopes "anchor")}})
    (fetch!)
    (is (= "<anchor@example.invalid>" (:incremental-last-message-id (cursor)))
        "the pass does not complete over the message it never read")
    (is (some #(= "Retried message moved; restarting at page one" (:error %))
              (get-in (store/read-state! (:state-file mailbox)) [:coverage :errors])))
    (fetch!)
    (is (= "<newest@example.invalid>" (:incremental-last-message-id (cursor))))
    (is (some #{"failed"} (staged-envelope-ids mailbox)))))

(defn- incremental-mailbox!
  "A scripted mailbox whose archive cursor finished its backfill at the given checkpoint."
  [prefix pages checkpoint]
  (let [{:keys [backfill-file provider-config] :as mailbox} (empty-end-mailbox! prefix pages 200)]
    (store/save-state! backfill-file {:collection-id "synthetic-collection"
                                      :fingerprint (cli/provider-fingerprint provider-config)
                                      :cursors {[:archive "All Mail"]
                                                (merge (assoc (backfill/initial-cursor) :phase :incremental
                                                              :complete? true)
                                                       checkpoint)}})
    mailbox))

(defn- fetch-at!
  "Fetch once at the given instant; answer the archive cursor and the coverage errors and notes."
  [{:keys [config-file backfill-file state-file]} at]
  (with-out-str (cli/main! {:command :fetch :config config-file :at at}))
  {:cursor (get-in (store/read-state! backfill-file) [:cursors [:archive "All Mail"]])
   :errors (mapv :error (get-in (store/read-state! state-file) [:coverage :errors]))
   :notes (mapv :note (get-in (store/read-state! state-file) [:coverage :notes]))})

(deftest a-promoted-checkpoint-that-was-deleted-does-not-stick-the-incremental-pass-test
  (let [{:keys [workspace] :as mailbox}
        (incremental-mailbox! "follow-up-gone-checkpoint-test"
                              {"1" {:envelopes (envelopes "newer" "failed") :nextPage "2"}
                               "2" {:envelopes (envelopes "anchor")}}
                              {:incremental-last-message-id "<anchor@example.invalid>"
                               :incremental-last-sent-at "2026-11-30T00:00:00Z"})
        marker (unreadable! workspace :archive "failed")
        at "2026-12-15T08:00:00Z"]
    (fetch-at! mailbox at)
    (.delete marker)
    (is (= "<newer@example.invalid>" (:incremental-last-message-id (:cursor (fetch-at! mailbox at))))
        "the resumed pass completes and promotes its pending checkpoint")
    (serve-pages! workspace {"1" {:envelopes (envelopes "newest" "failed") :nextPage "2"}
                             "2" {:envelopes (envelopes "anchor")}})
    (let [{:keys [cursor errors notes]} (fetch-at! mailbox at)]
      (is (= "<newest@example.invalid>" (:incremental-last-message-id cursor)))
      (is (= [] errors))
      (is (= ["Incremental checkpoint no longer found; the pass completed on the history read"] notes)))
    (is (= {:cursor-last "<newest@example.invalid>" :errors []}
           (let [{:keys [cursor errors]} (fetch-at! mailbox at)]
             {:cursor-last (:incremental-last-message-id cursor) :errors errors})))))

(deftest an-incremental-search-reaches-back-to-its-checkpoint-test
  (let [{:keys [workspace config-file] :as mailbox}
        (incremental-mailbox! "follow-up-window-test"
                              {"1" {:envelopes (envelopes "newest" "anchor")}}
                              {:incremental-last-message-id "<anchor@example.invalid>"
                               :incremental-last-sent-at "2026-11-15T08:00:00Z"})]
    (spit config-file (pr-str (assoc (read-string (slurp config-file)) :incremental-overlap-days 7)))
    (fetch-at! mailbox "2026-12-15T08:00:00Z")
    (is (str/includes? (slurp (str workspace "/archive-queries.log")) "date:32d"))))

(deftest pending-and-deliver-hide-candidates-older-than-the-configured-age-test
  (let [workspace (fixture/workspace! "follow-up-report-age-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        stored (report/record-follow-ups {} [{:thread-id "thread-old" :subject "Old question"
                                               :latest-sent-at "2025-01-01T00:00:00Z"}
                                              {:thread-id "thread-new" :subject "New question"
                                               :latest-sent-at "2026-12-01T00:00:00Z"}]
                                         "2026-12-14T08:00:00Z")
        shown (fn [command]
                (-> (with-out-str (cli/main! {:command command :config config-file
                                              :at "2026-12-15T08:00:00Z"}))
                    read-string
                    :follow-up
                    ((juxt #(mapv :subject (:candidates %)) :hidden-older-count :report-max-age-days))))]
    (store/save-state! state-file stored)
    (spit config-file (pr-str {:locale-files [] :messages-dir (str workspace "/messages")
                               :state-file state-file :report-max-age-days 365}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"] :providers []})
    (is (= [["New question"] 1 365] (shown :pending) (shown :deliver)))
    (is (= 2 (count (get-in (store/read-state! state-file) [:pending :follow-up :candidates]))))
    (spit config-file (pr-str (dissoc (read-string (slurp config-file)) :report-max-age-days)))
    (is (= [["New question"] 1 365] (shown :pending)) "an absent setting keeps the one-year default")
    (spit config-file (pr-str (assoc (read-string (slurp config-file)) :report-max-age-days nil)))
    (is (= [["Old question" "New question"] nil nil] (shown :pending)))))

(defn- staged-message-ids
  "The RFC Message-IDs staged in the backfill collection, in staging order."
  [{:keys [workspace backfill-file]}]
  (mapv :message-id (store/read-messages! (str workspace "/messages/"
                                               (:collection-id (store/read-state! backfill-file))))))

(def ^:private anonymous-restart
  "The coverage error of a page-top stop at a message that has neither ID."
  "Failed message has no ID; restarting at page one")

(deftest a-page-top-stop-by-message-id-retries-exactly-that-message-test
  (let [{:keys [workspace] :as mailbox}
        (empty-end-mailbox! "follow-up-message-id-stop-test"
                            {"1" {:envelopes (rfc-only-envelopes "a" "b") :nextPage "2"}
                             "2" {:envelopes (rfc-only-envelopes "f" "g")}}
                            200)
        marker (unreadable! workspace :archive "<f@example.invalid>")
        {stopped :cursor} (backfill-run! mailbox)]
    (is (= {:processed-count 2 :next-page "2" :page-complete? true :stopped-message-id "<f@example.invalid>"}
           (select-keys stopped [:processed-count :next-page :page-complete? :stopped-envelope-id
                                 :stopped-message-id])))
    (.delete marker)
    (let [{:keys [cursor errors]} (backfill-run! mailbox)]
      (is (= [true 4 nil] ((juxt :complete? :processed-count :stopped-message-id) cursor)))
      (is (= [] errors)))))

(deftest a-message-id-marker-moved-off-its-page-restarts-the-backfill-test
  (let [{:keys [workspace] :as mailbox}
        (empty-end-mailbox! "follow-up-message-id-shift-test"
                            {"1" {:envelopes (rfc-only-envelopes "a" "b") :nextPage "2"}
                             "2" {:envelopes (rfc-only-envelopes "f" "g")}}
                            200)
        marker (unreadable! workspace :archive "<f@example.invalid>")]
    (backfill-run! mailbox)
    (.delete marker)
    (serve-pages! workspace {"1" {:envelopes (rfc-only-envelopes "b" "f") :nextPage "2"}
                             "2" {:envelopes (rfc-only-envelopes "g")}})
    (let [{:keys [cursor errors]} (backfill-run! mailbox)]
      (is (= [false 0] ((juxt :complete? :processed-count) cursor)))
      (is (= ["Retried message moved; restarting at page one"] errors)))
    (is (= [true 3] ((juxt :complete? :processed-count) (:cursor (backfill-run! mailbox)))))
    (is (some #{"<f@example.invalid>"} (staged-message-ids mailbox)))))

(deftest an-incremental-page-top-stop-by-message-id-retries-that-message-test
  (let [{:keys [workspace] :as mailbox}
        (incremental-mailbox! "follow-up-message-id-incremental-test"
                              {"1" {:envelopes (rfc-only-envelopes "newest" "newer") :nextPage "2"}
                               "2" {:envelopes (rfc-only-envelopes "failed" "anchor")}}
                              {:incremental-last-message-id "<anchor@example.invalid>"})
        marker (unreadable! workspace :archive "<failed@example.invalid>")
        at "2026-12-15T08:00:00Z"]
    (is (= {:next-page "2" :page-complete? true :stopped-message-id "<failed@example.invalid>"}
           (select-keys (:cursor (fetch-at! mailbox at))
                        [:next-page :page-complete? :stopped-envelope-id :stopped-message-id])))
    (.delete marker)
    (serve-pages! workspace {"1" {:envelopes (rfc-only-envelopes "newest" "failed") :nextPage "2"}
                             "2" {:envelopes (rfc-only-envelopes "anchor")}})
    (let [{:keys [cursor errors]} (fetch-at! mailbox at)]
      (is (= "<anchor@example.invalid>" (:incremental-last-message-id cursor)))
      (is (= ["Retried message moved; restarting at page one"] errors)))
    (is (= "<newest@example.invalid>" (:incremental-last-message-id (:cursor (fetch-at! mailbox at)))))
    (is (some #{"<failed@example.invalid>"} (staged-message-ids mailbox)))))

(deftest an-id-less-page-top-stop-restarts-the-backfill-at-page-one-test
  (let [{:keys [workspace] :as mailbox}
        (empty-end-mailbox! "follow-up-anonymous-stop-test"
                            {"1" {:envelopes (rfc-only-envelopes "a" "b") :nextPage "2"}
                             "2" {:envelopes [id-less-envelope]}}
                            200)
        marker (unreadable! workspace :archive "")
        {:keys [cursor errors]} (backfill-run! mailbox)]
    (is (= {:processed-count 0 :complete? false}
           (select-keys cursor [:processed-count :complete? :next-page :stopped-envelope-id
                                :stopped-message-id]))
        "the position at the top of page 2 is not trusted")
    (is (= [anonymous-restart] errors))
    (.delete marker)
    (is (= [true 3] ((juxt :complete? :processed-count) (:cursor (backfill-run! mailbox)))))))

(deftest an-id-less-page-top-stop-restarts-the-incremental-pass-test
  (let [{:keys [workspace] :as mailbox}
        (incremental-mailbox! "follow-up-anonymous-incremental-test"
                              {"1" {:envelopes (rfc-only-envelopes "newest" "newer") :nextPage "2"}
                               "2" {:envelopes [id-less-envelope (first (rfc-only-envelopes "anchor"))]}}
                              {:incremental-last-message-id "<anchor@example.invalid>"})
        marker (unreadable! workspace :archive "")
        at "2026-12-15T08:00:00Z"
        {:keys [cursor errors]} (fetch-at! mailbox at)]
    (is (= {:incremental-last-message-id "<anchor@example.invalid>"}
           (select-keys cursor [:incremental-last-message-id :incremental-pending-message-id :next-page
                                :page-complete? :stopped-envelope-id :stopped-message-id])))
    (is (= [anonymous-restart] errors))
    (.delete marker)
    (is (= "<newest@example.invalid>" (:incremental-last-message-id (:cursor (fetch-at! mailbox at)))))))

(deftest a-stopped-read-defers-the-gone-checkpoint-note-until-its-pass-finishes-test
  (let [{:keys [workspace] :as mailbox}
        (incremental-mailbox! "follow-up-gone-checkpoint-stop-test"
                              {"1" {:envelopes (envelopes "newest" "failed")}}
                              {:incremental-last-message-id "<gone@example.invalid>"
                               :incremental-last-sent-at "2026-11-30T00:00:00Z"})
        marker (unreadable! workspace :archive "failed")
        at "2026-12-15T08:00:00Z"
        {:keys [cursor errors notes]} (fetch-at! mailbox at)]
    (is (= {:incremental-last-message-id "<gone@example.invalid>"
            :incremental-pending-message-id "<newest@example.invalid>"}
           (select-keys cursor [:incremental-last-message-id :incremental-pending-message-id]))
        "the prefix progresses and the old checkpoint stays")
    (is (= [] errors))
    (is (= ["Read failed; the next run resumes at it"] notes))
    (.delete marker)
    (let [{:keys [cursor errors notes]} (fetch-at! mailbox at)]
      (is (= "<newest@example.invalid>" (:incremental-last-message-id cursor)))
      (is (= [] errors))
      (is (= ["Incremental checkpoint no longer found; the pass completed on the history read"] notes)))))

(deftest a-first-read-failure-reports-no-advance-test
  (let [{:keys [workspace config-file backfill-file]}
        (empty-end-mailbox! "follow-up-first-read-advance-test"
                            {"1" {:envelopes (envelopes "one" "two")}}
                            200)
        _ (unreadable! workspace :archive "one")
        printed (read-string (with-out-str (cli/main! {:command :backfill :config config-file})))]
    (is (= [false] (mapv :advanced? (:providers printed))))
    (is (= "one" (get-in (store/read-state! backfill-file) [:cursors [:archive "All Mail"] :stopped-envelope-id]))
        "the stop marker is still stored")))

(defn- backfill-chunk!
  "Run one backfill chunk; answer the archive cursor, coverage and the printed advance."
  [{:keys [config-file state-file backfill-file]}]
  (let [printed (read-string (with-out-str (cli/main! {:command :backfill :config config-file})))
        coverage (:coverage (store/read-state! state-file))]
    {:cursor (get-in (store/read-state! backfill-file) [:cursors [:archive "All Mail"]])
     :errors (mapv :error (:errors coverage))
     :notes (mapv (juxt :note :count) (:notes coverage))
     :complete? (:complete? coverage)
     :advanced? (:advanced? (first (:providers printed)))}))

(defn- stuck-runs
  "How many runs in a row the archive cursor stopped at the same failed read."
  [cursor]
  (get-in cursor [:stuck-read :runs]))

(defn- set-config!
  "Change one top-level setting of a scripted workspace's configuration."
  [config-file setting value]
  (spit config-file (pr-str (assoc (read-string (slurp config-file)) setting value))))

(def ^:private stuck-skip-note
  "The coverage note of a mailbox with one message skipped after stuck reads."
  ["Unreadable messages skipped" 1])

(deftest a-read-stuck-for-three-runs-is-skipped-and-recorded-test
  (let [{:keys [workspace config-file] :as mailbox}
        (empty-end-mailbox! "follow-up-stuck-read-test"
                            {"1" {:envelopes (envelopes "a" "b") :nextPage "2"}
                             "2" {:envelopes (envelopes "f" "g")}}
                            200)
        _ (unreadable! workspace :archive "f")
        first-run (backfill-chunk! mailbox)
        second-run (backfill-chunk! mailbox)]
    (is (= [2 1 "f"] ((juxt :processed-count stuck-runs :stopped-envelope-id) (:cursor first-run))))
    (is (= [2 2 false] [(:processed-count (:cursor second-run)) (stuck-runs (:cursor second-run))
                        (:advanced? second-run)]))
    (is (= [["Read failed; the next run resumes at it" 1]] (:notes second-run)))
    (let [{:keys [cursor errors notes complete? advanced?]} (backfill-chunk! mailbox)]
      (is (= {:complete? true :processed-count 3 :skipped-read-ids [[:envelope "f"]]}
             (select-keys cursor [:complete? :processed-count :skipped-read-ids :stuck-read :stopped-envelope-id])))
      (is (= [[] [stuck-skip-note] false true] [errors notes complete? advanced?])
          "the skip is a note that keeps the history partial"))
    (is (= ["a" "b" "g"] (staged-envelope-ids mailbox)))
    (is (= [1] (->> (read-string (with-out-str (cli/main! {:command :backfill-status :config config-file})))
                    :cursors vals (map :skipped-read-count))))))

(deftest a-read-that-succeeds-on-the-third-run-is-not-skipped-test
  (let [{:keys [workspace] :as mailbox}
        (empty-end-mailbox! "follow-up-transient-read-test"
                            {"1" {:envelopes (envelopes "a" "b") :nextPage "2"}
                             "2" {:envelopes (envelopes "f" "g")}}
                            200)
        marker (unreadable! workspace :archive "f")]
    (backfill-chunk! mailbox)
    (backfill-chunk! mailbox)
    (.delete marker)
    (let [{:keys [cursor notes]} (backfill-chunk! mailbox)]
      (is (= {:complete? true :processed-count 4}
             (select-keys cursor [:complete? :processed-count :skipped-read-ids :stuck-read])))
      (is (= [] notes)))))

(deftest a-stop-beside-a-search-failure-never-counts-toward-a-skip-test
  (let [{:keys [workspace] :as mailbox}
        (empty-end-mailbox! "follow-up-stuck-outage-test"
                            {"1" {:envelopes (envelopes "a" "b") :nextPage "2"}
                             "2" {:envelopes (envelopes "f" "g") :nextPage "3"}}
                            200)
        _ (unreadable! workspace :archive "f")
        runs (vec (repeatedly 4 #(backfill-chunk! mailbox)))]
    (is (= [[0 nil] [0 nil] [0 nil] [0 nil]]
           (mapv (comp (juxt :processed-count stuck-runs) :cursor) runs))
        "page three's search keeps failing, so the chunk holds and the stuck read is never counted")
    (is (every? #(nil? (get-in % [:cursor :skipped-read-ids])) runs))
    (serve-pages! workspace {"1" {:envelopes (envelopes "a" "b") :nextPage "2"}
                             "2" {:envelopes (envelopes "f" "g") :nextPage "3"}
                             "3" {:envelopes []}})
    (is (= 1 (stuck-runs (:cursor (backfill-chunk! mailbox)))))))

(deftest a-nil-run-limit-never-skips-a-stuck-read-test
  (let [{:keys [workspace config-file] :as mailbox}
        (empty-end-mailbox! "follow-up-stuck-disabled-test"
                            {"1" {:envelopes (envelopes "a" "b") :nextPage "2"}
                             "2" {:envelopes (envelopes "f" "g")}}
                            200)]
    (unreadable! workspace :archive "f")
    (set-config! config-file :stuck-read-skip-after-runs nil)
    (let [last-run (last (repeatedly 4 #(backfill-chunk! mailbox)))]
      (is (= [false 2 4 nil] ((juxt :complete? :processed-count stuck-runs :skipped-read-ids) (:cursor last-run)))))))

(deftest an-id-less-stuck-read-is-skipped-after-three-page-one-restarts-test
  (let [{:keys [workspace] :as mailbox}
        (empty-end-mailbox! "follow-up-stuck-id-less-test"
                            {"1" {:envelopes (rfc-only-envelopes "a" "b") :nextPage "2"}
                             "2" {:envelopes [id-less-envelope (first (rfc-only-envelopes "g"))]}}
                            200)
        _ (unreadable! workspace :archive "")
        restarts (vec (repeatedly 2 #(backfill-chunk! mailbox)))]
    (is (= [[0 1] [0 2]] (mapv (comp (juxt :processed-count stuck-runs) :cursor) restarts))
        "each run restarts at page one, and the count survives the restart")
    (is (= [["Failed message has no ID; restarting at page one"]] (distinct (map :errors restarts))))
    (let [{:keys [cursor errors notes]} (backfill-chunk! mailbox)]
      (is (= [true 3 nil] ((juxt :complete? :processed-count stuck-runs) cursor)))
      (is (= :digest (ffirst (:skipped-read-ids cursor))))
      (is (= [[] [stuck-skip-note]] [errors notes])))))

(deftest an-incremental-read-stuck-for-three-fetches-is-skipped-test
  (let [{:keys [workspace] :as mailbox}
        (incremental-mailbox! "follow-up-stuck-incremental-test"
                              {"1" {:envelopes (envelopes "newest" "newer") :nextPage "2"}
                               "2" {:envelopes (envelopes "failed" "anchor")}}
                              {:incremental-last-message-id "<anchor@example.invalid>"})
        _ (unreadable! workspace :archive "failed")
        at "2026-12-15T08:00:00Z"
        fetches (vec (repeatedly 2 #(fetch-at! mailbox at)))]
    (is (= [[1 "<anchor@example.invalid>"] [2 "<anchor@example.invalid>"]]
           (mapv (comp (juxt stuck-runs :incremental-last-message-id) :cursor) fetches)))
    (let [{:keys [cursor errors notes]} (fetch-at! mailbox at)]
      (is (= {:incremental-last-message-id "<newest@example.invalid>" :skipped-read-ids [[:envelope "failed"]]}
             (select-keys cursor [:incremental-last-message-id :incremental-pending-message-id :next-page
                                  :skipped-read-ids :stuck-read :stopped-envelope-id])))
      (is (= [] errors))
      (is (= ["Unreadable messages skipped"] notes)))))

(defn- seed-cursor!
  "Store a backfill cursor for the scripted archive mailbox under the current fingerprint."
  [{:keys [backfill-file provider-config]} cursor]
  (store/save-state! backfill-file {:collection-id "synthetic-collection"
                                    :fingerprint (cli/provider-fingerprint provider-config)
                                    :cursors {[:archive "All Mail"] cursor}}))

(deftest a-message-skipped-before-is-skipped-again-at-once-test
  (let [{:keys [workspace] :as mailbox}
        (empty-end-mailbox! "follow-up-skipped-again-test"
                            {"1" {:envelopes (envelopes "a" "f") :nextPage "2"}
                             "2" {:envelopes (envelopes "g" "h")}}
                            200)]
    (unreadable! workspace :archive "f")
    (unreadable! workspace :archive "g")
    (seed-cursor! mailbox (assoc (backfill/initial-cursor) :skipped-read-ids [[:envelope "f"] [:envelope "g"]]))
    (let [{:keys [cursor errors notes]} (backfill-chunk! mailbox)]
      (is (= {:complete? true :processed-count 2 :skipped-read-ids [[:envelope "f"] [:envelope "g"]]}
             (select-keys cursor [:complete? :processed-count :skipped-read-ids :stuck-read]))
          "after a page-one restart, known stuck reads do not wait three more runs")
      (is (= [[] [["Unreadable messages skipped" 2]]] [errors notes])))
    (is (= ["a" "h"] (staged-envelope-ids mailbox)))))

(deftest a-skipped-message-read-later-leaves-the-record-test
  (let [{:as mailbox}
        (incremental-mailbox! "follow-up-skipped-read-later-test"
                              {"1" {:envelopes (envelopes "newest" "failed" "anchor")}}
                              {:incremental-last-message-id "<anchor@example.invalid>"
                               :skipped-read-ids [[:envelope "failed"] [:envelope "other"]]})
        {:keys [cursor notes]} (fetch-at! mailbox "2026-12-15T08:00:00Z")]
    (is (= [[:envelope "other"]] (:skipped-read-ids cursor)))
    (is (= ["Unreadable messages skipped"] notes))
    (is (= 1 (backfill/skipped-read-count cursor)))))

(deftest skipping-past-a-stuck-read-counts-an-undecodable-envelope-on-its-page-once-test
  (let [{:keys [workspace] :as mailbox}
        (empty-end-mailbox! "follow-up-stuck-undecodable-test"
                            {"1" {:envelopes (envelopes "a" "b") :nextPage "2"}
                             "2" {:envelopes (envelopes "f" "g") :errors [{:id nil}]}}
                            200)]
    (unreadable! workspace :archive "f")
    (let [last-run (last (repeatedly 3 #(backfill-chunk! mailbox)))]
      (is (= [true [[:envelope "f"]] 1]
             ((juxt :complete? :skipped-read-ids backfill/skipped-envelope-count) (:cursor last-run))))
      (is (= [["Undecodable envelopes skipped" 1] stuck-skip-note] (:notes last-run))))))

(defn- update-cursor!
  "Change the stored archive cursor of a scripted workspace."
  [{:keys [backfill-file]} f & args]
  (let [state (store/read-state! backfill-file)]
    (store/save-state! backfill-file (apply update-in state [:cursors [:archive "All Mail"]] f args))))

(deftest skip-continuations-share-the-page-budget-of-the-chunk-test
  (let [{:keys [workspace config-file] :as mailbox}
        (empty-end-mailbox! "follow-up-skip-page-budget-test"
                            {"1" {:envelopes (envelopes "a" "f") :nextPage "2"}
                             "2" {:envelopes (envelopes "x" "g" "h") :nextPage "3"}
                             "3" {:envelopes (envelopes "z")}}
                            200)]
    (unreadable! workspace :archive "f")
    (unreadable! workspace :archive "g")
    (spit config-file (pr-str (assoc-in (read-string (slurp config-file)) [:mail :max-pages] 2)))
    (seed-cursor! mailbox (assoc (backfill/initial-cursor) :skipped-read-ids [[:envelope "f"] [:envelope "g"]]))
    (let [{:keys [cursor]} (backfill-chunk! mailbox)]
      (is (= #{"1" "2"} (set (map #(first (str/split % #" ")) (str/split-lines (slurp (str workspace "/archive-queries.log"))))))
          "two skips never list a third page")
      (is (= ["a" "x" "h"] (staged-envelope-ids mailbox)))
      (is (= {:complete? false :next-page "2" :resume-envelope-id "h"}
             (select-keys cursor [:complete? :next-page :resume-envelope-id]))))))

(defn- retry-moved-onto-a-stuck-read!
  "Move a page-top retry's message off its page so the run stops at g, stuck twice."
  [{:keys [workspace] :as mailbox} pages failed-marker]
  (update-cursor! mailbox assoc :stuck-read {:identity [:envelope "g"] :runs 2})
  (.delete failed-marker)
  (serve-pages! workspace pages)
  (unreadable! workspace :archive "g"))

(deftest a-backfill-stop-whose-retry-moved-neither-counts-nor-skips-test
  (let [{:keys [workspace] :as mailbox}
        (empty-end-mailbox! "follow-up-moved-stuck-test"
                            {"1" {:envelopes (envelopes "a" "b") :nextPage "2"}
                             "2" {:envelopes (envelopes "f" "g")}}
                            200)
        marker (unreadable! workspace :archive "f")]
    (backfill-chunk! mailbox)
    (retry-moved-onto-a-stuck-read! mailbox {"1" {:envelopes (envelopes "b" "f") :nextPage "2"}
                                             "2" {:envelopes (envelopes "g" "h")}}
                                    marker)
    (let [{:keys [cursor errors]} (backfill-chunk! mailbox)]
      (is (= {:processed-count 0 :stuck-read {:identity [:envelope "g"] :runs 2}}
             (select-keys cursor [:processed-count :stuck-read :skipped-read-ids])))
      (is (= ["Retried message moved; restarting at page one"] errors)))))

(deftest an-incremental-stop-whose-retry-moved-neither-counts-nor-skips-test
  (let [{:keys [workspace] :as mailbox}
        (incremental-mailbox! "follow-up-moved-stuck-incremental-test"
                              {"1" {:envelopes (envelopes "newest" "newer") :nextPage "2"}
                               "2" {:envelopes (envelopes "failed" "anchor")}}
                              {:incremental-last-message-id "<anchor@example.invalid>"})
        marker (unreadable! workspace :archive "failed")
        at "2026-12-15T08:00:00Z"]
    (fetch-at! mailbox at)
    (retry-moved-onto-a-stuck-read! mailbox {"1" {:envelopes (envelopes "newest" "failed") :nextPage "2"}
                                             "2" {:envelopes (envelopes "g" "anchor")}}
                                    marker)
    (let [{:keys [cursor errors]} (fetch-at! mailbox at)]
      (is (= {:stuck-read {:identity [:envelope "g"] :runs 2}}
             (select-keys cursor [:stuck-read :skipped-read-ids])))
      (is (= ["Retried message moved; restarting at page one"] errors)))))

(deftest skips-never-read-beyond-the-chunk-and-defer-past-the-skipped-message-test
  (let [{:keys [workspace] :as mailbox}
        (empty-end-mailbox! "follow-up-skip-envelope-budget-test"
                            {"1" {:envelopes (envelopes "f" "g" "h")}}
                            1)
        _ (unreadable! workspace :archive "f")
        _ (unreadable! workspace :archive "g")
        _ (seed-cursor! mailbox (assoc (backfill/initial-cursor) :skipped-read-ids [[:envelope "f"] [:envelope "g"]]))
        first-run (:cursor (backfill-chunk! mailbox))]
    (is (= [[] 0 [[:envelope "f"]]]
           [(staged-envelope-ids mailbox) (:processed-count first-run) (:deferred-skips first-run)])
        "a one-message chunk spends its budget on f and defers past it")
    (is (= [[:envelope "f"] [:envelope "g"]] (:deferred-skips (:cursor (backfill-chunk! mailbox))))
        "the next run starts past f, spends its budget on g, and defers past it too")
    (let [{:keys [cursor notes]} (backfill-chunk! mailbox)]
      (is (= ["h"] (staged-envelope-ids mailbox)))
      (is (= {:complete? true :processed-count 1 :skipped-read-ids [[:envelope "f"] [:envelope "g"]]}
             (select-keys cursor [:complete? :processed-count :skipped-read-ids :deferred-skips])))
      (is (= [["Unreadable messages skipped" 2]] notes)))))

(deftest a-deferred-id-less-skip-at-a-page-top-does-not-restart-the-pass-test
  (let [{:keys [workspace] :as mailbox}
        (empty-end-mailbox! "follow-up-deferred-id-less-test"
                            {"1" {:envelopes (rfc-only-envelopes "a" "b") :nextPage "2"}
                             "2" {:envelopes [id-less-envelope (first (rfc-only-envelopes "g"))]}}
                            3)
        id-less (mail/read-identity id-less-envelope)
        _ (unreadable! workspace :archive "")
        _ (seed-cursor! mailbox (assoc (backfill/initial-cursor) :skipped-read-ids [id-less]))
        {:keys [cursor errors]} (backfill-chunk! mailbox)]
    (is (= {:processed-count 2 :next-page "2" :page-complete? true :deferred-skips [id-less]}
           (select-keys cursor [:processed-count :next-page :page-complete? :deferred-skips]))
        "the third envelope of the chunk is the skipped one, so the skip waits for the next run")
    (is (= [] errors) "a deferred skip is not an unnamed page-top retry, so nothing restarts")
    (let [{:keys [cursor]} (backfill-chunk! mailbox)]
      (is (= [true 3 nil] ((juxt :complete? :processed-count :deferred-skips) cursor))))))

(defn- backfill-at!
  "Run one backfill chunk at an instant; answer the archive cursor, coverage and advance."
  [{:keys [config-file state-file backfill-file]} at]
  (let [printed (read-string (with-out-str (cli/main! {:command :backfill :config config-file :at at})))
        coverage (:coverage (store/read-state! state-file))]
    {:cursor (get-in (store/read-state! backfill-file) [:cursors [:archive "All Mail"]])
     :errors (mapv :error (:errors coverage))
     :notes (set (map (juxt :note :count) (:notes coverage)))
     :complete? (:complete? coverage)
     :advanced? (:advanced? (first (:providers printed)))}))

(def ^:private expiry-note
  "The coverage note of a run in which one skip record expired."
  ["Skipped reads expired" 1])

(deftest an-expired-skip-is-read-afresh-and-needs-three-runs-again-test
  (let [{:keys [workspace] :as mailbox}
        (empty-end-mailbox! "follow-up-expired-skip-test" {"1" {:envelopes (envelopes "a" "f")}} 200)
        _ (unreadable! workspace :archive "f")
        _ (seed-cursor! mailbox (assoc (backfill/initial-cursor)
                                       :skipped-read-ids [[:envelope "f"] [:envelope "kept"]]
                                       :skipped-read-at {[:envelope "f"] "2026-11-01T00:00:00Z"
                                                         [:envelope "kept"] "2026-12-10T00:00:00Z"}))
        at "2026-12-15T08:00:00Z"
        {:keys [cursor notes]} (backfill-at! mailbox at)]
    (is (= {:processed-count 1 :stuck-read {:identity [:envelope "f"] :runs 1}
            :skipped-read-ids [[:envelope "kept"]] :skipped-read-at {[:envelope "kept"] "2026-12-10T00:00:00Z"}}
           (select-keys cursor [:processed-count :stuck-read :skipped-read-ids :skipped-read-at]))
        "f expired, so its failed read counts from one instead of being skipped at once")
    (is (= #{["Unreadable messages skipped" 1] expiry-note ["Read failed; the next run resumes at it" 1]} notes))
    (is (= 2 (stuck-runs (:cursor (backfill-at! mailbox at)))) "the 3-run rule counts f again")
    (let [{:keys [cursor notes]} (backfill-at! mailbox "2026-12-16T08:00:00Z")]
      (is (= {:complete? true :processed-count 1
              :skipped-read-ids [[:envelope "f"] [:envelope "kept"]]
              :skipped-read-at {[:envelope "f"] "2026-12-16T08:00:00Z" [:envelope "kept"] "2026-12-10T00:00:00Z"}}
             (select-keys cursor [:complete? :processed-count :skipped-read-ids :skipped-read-at :stuck-read]))
          "the third stuck run skips f again, timed by that run")
      (is (= #{["Unreadable messages skipped" 2]} notes)))))

(deftest an-expiry-alone-is-not-progress-and-no-longer-keeps-history-partial-test
  (let [mailbox (empty-end-mailbox! "follow-up-expiry-complete-test" {"1" {:envelopes (envelopes "a")}} 200)
        _ (seed-cursor! mailbox (assoc (backfill/initial-cursor) :phase :incremental :complete? true
                                       :processed-count 1 :skipped-read-ids [[:envelope "x"]]
                                       :skipped-read-at {[:envelope "x"] "2026-11-01T00:00:00Z"}))
        {:keys [cursor notes complete? advanced?]} (backfill-at! mailbox "2026-12-15T08:00:00Z")]
    (is (= [false #{expiry-note} true] [advanced? notes complete?]))
    (is (= {:processed-count 1} (select-keys cursor [:processed-count :skipped-read-ids :skipped-read-at])))))

(deftest a-skip-record-without-a-time-is-timed-on-first-load-test
  (let [mailbox (empty-end-mailbox! "follow-up-legacy-skip-test" {"1" {:envelopes (envelopes "a")}} 200)
        _ (seed-cursor! mailbox (assoc (backfill/initial-cursor) :phase :incremental :complete? true
                                       :processed-count 1 :skipped-read-ids [[:envelope "x"]]))
        first-load (backfill-at! mailbox "2026-12-15T08:00:00Z")]
    (is (= [{[:envelope "x"] "2026-12-15T08:00:00Z"} #{["Unreadable messages skipped" 1]} false]
           [(:skipped-read-at (:cursor first-load)) (:notes first-load) (:complete? first-load)])
        "an untimed record is never dropped at once")
    (is (= [[:envelope "x"]] (:skipped-read-ids (:cursor (backfill-at! mailbox "2027-01-14T08:00:00Z"))))
        "thirty days to the second is not yet older than the expiry")
    (is (= [#{expiry-note} true nil]
           ((juxt :notes :complete? (comp :skipped-read-ids :cursor)) (backfill-at! mailbox "2027-01-14T08:00:01Z"))))))

(deftest incremental-fetches-expire-skip-records-and-deferred-skips-test
  (let [{:keys [state-file] :as mailbox}
        (incremental-mailbox! "follow-up-incremental-expiry-test"
                              {"1" {:envelopes (envelopes "newest" "anchor")}}
                              {:incremental-last-message-id "<anchor@example.invalid>"
                               :skipped-read-ids [[:envelope "x"] [:envelope "y"]]
                               :skipped-read-at {[:envelope "x"] "2026-11-01T00:00:00Z"
                                                 [:envelope "y"] "2026-12-10T00:00:00Z"}
                               :deferred-skips [[:envelope "x"]]})
        {:keys [cursor notes]} (fetch-at! mailbox "2026-12-15T08:00:00Z")]
    (is (= {:skipped-read-ids [[:envelope "y"]] :skipped-read-at {[:envelope "y"] "2026-12-10T00:00:00Z"}}
           (select-keys cursor [:skipped-read-ids :skipped-read-at :deferred-skips])))
    (is (= #{"Skipped reads expired" "Unreadable messages skipped"} (set notes)))
    (is (false? (get-in (store/read-state! state-file) [:coverage :complete?])))
    (let [{:keys [cursor notes]} (fetch-at! mailbox "2027-01-15T08:00:00Z")]
      (is (nil? (:skipped-read-ids cursor)))
      (is (= ["Skipped reads expired"] notes))
      (is (true? (get-in (store/read-state! state-file) [:coverage :complete?]))
          "once every record expired the coverage is complete again"))))

(deftest a-nil-expiry-keeps-skip-records-forever-test
  (let [{:keys [config-file] :as mailbox}
        (empty-end-mailbox! "follow-up-no-expiry-test" {"1" {:envelopes (envelopes "a")}} 200)]
    (set-config! config-file :skipped-read-expiry-days nil)
    (seed-cursor! mailbox (assoc (backfill/initial-cursor) :phase :incremental :complete? true
                                 :processed-count 1 :skipped-read-ids [[:envelope "x"]]
                                 :skipped-read-at {[:envelope "x"] "2020-01-01T00:00:00Z"}))
    (is (= [#{["Unreadable messages skipped" 1]} [[:envelope "x"]]]
           ((juxt :notes (comp :skipped-read-ids :cursor)) (backfill-at! mailbox "2026-12-15T08:00:00Z"))))))

(deftest a-huge-expiry-keeps-skip-records-and-the-run-succeeds-test
  (let [{:keys [config-file] :as mailbox}
        (empty-end-mailbox! "follow-up-huge-expiry-test" {"1" {:envelopes (envelopes "a")}} 200)]
    (set-config! config-file :skipped-read-expiry-days Long/MAX_VALUE)
    (seed-cursor! mailbox (assoc (backfill/initial-cursor) :phase :incremental :complete? true
                                 :processed-count 1 :skipped-read-ids [[:envelope "x"]]
                                 :skipped-read-at {[:envelope "x"] "2000-01-01T00:00:00Z"}))
    (is (= [#{["Unreadable messages skipped" 1]} [[:envelope "x"]]]
           ((juxt :notes (comp :skipped-read-ids :cursor)) (backfill-at! mailbox "2026-12-15T08:00:00Z"))))))

(deftest an-expired-id-less-skip-that-was-also-stuck-counts-afresh-test
  (let [{:keys [workspace] :as mailbox}
        (empty-end-mailbox! "follow-up-expired-stuck-twin-test"
                            {"1" {:envelopes (into (rfc-only-envelopes "a") [id-less-envelope id-less-envelope])}}
                            200)
        twin (mail/read-identity id-less-envelope)
        _ (unreadable! workspace :archive "")
        _ (seed-cursor! mailbox (assoc (backfill/initial-cursor) :skipped-read-ids [twin]
                                       :skipped-read-at {twin "2026-12-01T00:00:00Z"}))
        twins-run (:cursor (backfill-at! mailbox "2026-12-02T00:00:00Z"))]
    (is (= [{:identity twin :runs 1} [twin]] ((juxt :stuck-read :skipped-read-ids) twins-run))
        "the first twin is skipped at once and the second stops, so the message is both stuck and skipped")
    (is (= {:identity twin :runs 1} (:stuck-read (:cursor (backfill-at! mailbox "2027-01-15T00:00:00Z"))))
        "once the skip expires, the old count is forgotten and the stop counts from one")))

(deftest a-refused-configuration-names-its-config-file-test
  (let [workspace (fixture/workspace! "follow-up-refused-config-test")
        config-file (str workspace "/config.edn")]
    (spit config-file (pr-str {:locale-files [] :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"] :providers []})
    (is (= {:config config-file}
           (try
             (cli/main! {:command :fetch :config config-file})
             (catch clojure.lang.ExceptionInfo refusal (ex-data refusal)))))))

(defn- partly-paged-mailboxes!
  "A page-capable and an MCP mailbox whose stored cursors both finished their backfill."
  [prefix]
  (let [{:keys [config-file backfill-file provider-config] :as mailboxes}
        (empty-end-mailbox! prefix {"1" {:envelopes []}} 200)
        partly-paged (update provider-config :providers conj {:id :gmail :type :mcp :mailbox "All Mail"})
        finished (assoc (backfill/initial-cursor) :phase :incremental :complete? true)]
    (fixture/configure-mail! config-file partly-paged)
    (store/save-state! backfill-file {:collection-id "synthetic-collection"
                                      :fingerprint (cli/provider-fingerprint partly-paged)
                                      :cursors {[:archive "All Mail"] finished [:gmail "All Mail"] finished}})
    (assoc mailboxes :provider-config partly-paged)))

(deftest one-mailbox-without-pages-makes-every-fetch-a-disposable-collection-test
  (let [{:keys [config-file state-file]} (partly-paged-mailboxes! "follow-up-partly-paged-fetch-test")
        collection-id! (fn []
                         (with-out-str (cli/main! {:command :fetch :config config-file}))
                         (get-in (store/read-state! state-file) [:coverage :collection-id]))
        collection-ids [(collection-id!) (collection-id!)]]
    (is (every? #(re-find #"\S" (str %)) collection-ids))
    (is (= 3 (count (distinct (conj collection-ids "synthetic-collection")))))))

(deftest one-mailbox-without-pages-makes-a-scanned-collection-consumed-test
  (let [{:keys [config-file state-file provider-config]} (partly-paged-mailboxes! "follow-up-partly-paged-scan-test")]
    (store/save-state! state-file {:coverage {:complete? true :errors [] :pending-providers [] :consumed? false
                                              :provider-fingerprint (cli/provider-fingerprint provider-config)
                                              :collection-id "synthetic-collection"}})
    (with-out-str (cli/main! {:command :scan :config config-file :at "2026-12-14T08:00:00Z"}))
    (is (true? (get-in (store/read-state! state-file) [:coverage :consumed?])))))

(deftest one-mailbox-without-pages-refuses-an-explicit-backfill-test
  (let [{:keys [config-file backfill-file]} (partly-paged-mailboxes! "follow-up-partly-paged-backfill-test")
        stored (store/read-state! backfill-file)]
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"page-capable providers"
                          (cli/main! {:command :backfill :config config-file})))
    (is (= stored (store/read-state! backfill-file)))))

(deftest a-failed-message-that-gained-an-envelope-id-is-recognised-on-its-page-test
  (let [{:keys [workspace] :as mailbox}
        (empty-end-mailbox! "follow-up-gained-envelope-id-test"
                            {"1" {:envelopes (envelopes "a") :nextPage "2"}
                             "2" {:envelopes (rfc-only-envelopes "f")}}
                            200)
        _ (unreadable! workspace :archive "<f@example.invalid>")
        {stopped :cursor} (backfill-run! mailbox)
        _ (serve-pages! workspace {"1" {:envelopes (envelopes "a") :nextPage "2"}
                                   "2" {:envelopes (envelopes "g" "f")}})
        _ (unreadable! workspace :archive "f")
        {:keys [cursor errors]} (backfill-run! mailbox)]
    (is (= "<f@example.invalid>" (:stopped-message-id stopped)))
    (is (= [] errors) "the run tried the same message again, so it has not moved")
    (is (= {:processed-count 2 :next-page "2" :page-complete? false :resume-envelope-id "g"
            :stopped-envelope-id "f"}
           (select-keys cursor [:processed-count :next-page :page-complete? :resume-envelope-id
                                :stopped-envelope-id :stopped-message-id])))))

(deftest a-fetch-that-dies-while-storing-mail-leaves-incomplete-coverage-test
  (let [{:keys [config-file state-file]}
        (incremental-mailbox! "follow-up-interrupted-fetch-test" {"1" {:envelopes (envelopes "new")}} {})]
    (with-redefs [store/append-messages! (fn [_ _] (throw (java.io.IOException. "synthetic write failure")))]
      (is (thrown? java.io.IOException (cli/main! {:command :fetch :config config-file}))))
    (is (= {:complete? false :consumed? false :collection-id "synthetic-collection"
            :errors [{:provider :collection :error "Collection staging in progress"}]}
           (select-keys (:coverage (store/read-state! state-file))
                        [:complete? :consumed? :collection-id :errors])))))

(deftest messages-whose-message-id-is-not-text-are-told-apart-by-envelope-test
  (let [{:keys [config-file staged-file collection-id]} (staged-mcp-collection! "follow-up-numeric-id-test")
        listed (mapv (fn [id] {:id id :messageId 7}) ["1" "2"])]
    (fixture/staged-file! staged-file {:pages [{:envelopes listed}]
                                       :reads (mapv #(assoc % :date "2026-12-01T00:00:00Z"
                                                            :from {:email "friend@example.invalid"})
                                                    listed)})
    (is (= 2 (:messages-staged
              (read-string (with-out-str (cli/main! {:command :stage :config config-file :provider-id :gmail
                                                     :collection-id collection-id :staged-file staged-file}))))))))

(deftest a-backfill-of-finished-history-reports-nothing-new-test
  (let [{:keys [config-file] :as mailbox}
        (empty-end-mailbox! "follow-up-finished-backfill-test" {"1" {:envelopes (envelopes "a")}} 200)]
    (seed-cursor! mailbox {:phase :incremental :complete? true})
    (is (= {:messages-staged 0 :complete? true
            :backfill [{:provider :archive :processed-count 0 :complete? true}]
            :providers [{:provider :archive :complete? true :advanced? false :messages-staged 0}]}
           (select-keys (read-string (with-out-str (cli/main! {:command :backfill :config config-file})))
                        [:messages-staged :complete? :backfill :providers])))))

(deftest stored-cursors-and-their-status-name-their-format-version-test
  (let [{:keys [config-file backfill-file] :as mailbox}
        (empty-end-mailbox! "follow-up-cursor-version-test" {"1" {:envelopes (envelopes "a")}} 200)]
    (backfill-run! mailbox)
    (is (= 1 (:version (store/read-state! backfill-file))))
    (is (= 1 (:version (read-string (with-out-str (cli/main! {:command :backfill-status :config config-file}))))))))

(deftest a-capped-chunk-advances-when-any-message-can-anchor-it-test
  (let [mailbox (empty-end-mailbox! "follow-up-partly-anchored-chunk-test"
                                    {"1" {:envelopes (into [id-less-envelope] (envelopes "a" "b"))}}
                                    2)
        {:keys [cursor errors]} (backfill-run! mailbox)]
    (is (= [] errors))
    (is (= {:processed-count 2 :last-message-id "<a@example.invalid>"}
           (select-keys cursor [:processed-count :last-message-id])))))

(defn- bare-envelopes
  "Synthetic search envelopes that have provider IDs but no RFC Message-IDs, read back alike."
  [& ids]
  (mapv (fn [id] {:id (str "bare-" id)}) ids))

(deftest a-page-of-mail-without-message-ids-is-read-to-its-last-message-test
  (let [mailbox (empty-end-mailbox! "follow-up-bare-page-test"
                                    {"1" {:envelopes (into (envelopes "a") (bare-envelopes "u" "v" "w" "x"))}}
                                    2)
        runs (vec (repeatedly 3 #(backfill-run! mailbox)))]
    (is (= [[] [] []] (mapv :errors runs)))
    (is (= [2 4 5] (mapv (comp :processed-count :cursor) runs)) "every run reads on")
    (is (= [nil nil true] (mapv #(when (:complete? (:cursor %)) true) runs)))
    (is (= ["a" "bare-u" "bare-v" "bare-w" "bare-x"] (staged-envelope-ids mailbox)))))

(deftest a-chunk-ending-with-a-page-without-message-ids-moves-on-test
  (let [mailbox (empty-end-mailbox! "follow-up-bare-whole-page-test"
                                    {"1" {:envelopes (bare-envelopes "u" "v") :nextPage "2"}
                                     "2" {:envelopes (envelopes "c")}}
                                    2)
        first-run (backfill-run! mailbox)
        second-run (backfill-run! mailbox)]
    (is (= [[] []] (mapv :errors [first-run second-run])))
    (is (= {:processed-count 2 :resume-envelope-id "bare-v"}
           (select-keys (:cursor first-run) [:processed-count :next-page :page-complete? :resume-envelope-id])))
    (is (= [3 true] ((juxt :processed-count :complete?) (:cursor second-run))))
    (is (= ["bare-u" "bare-v" "c"] (staged-envelope-ids mailbox)))))

(deftest mail-deleted-between-runs-never-hides-mail-that-moved-to-a-read-page-test
  (let [pages {"1" {:envelopes (envelopes "a" "b") :nextPage "2"}
               "2" {:envelopes (envelopes "c" "d") :nextPage "3"}
               "3" {:envelopes (envelopes "e")}}
        without-a {"1" {:envelopes (envelopes "b" "c") :nextPage "2"}
                   "2" {:envelopes (envelopes "d" "e")}}
        without-b {"1" {:envelopes (envelopes "a" "c") :nextPage "2"}
                   "2" {:envelopes (envelopes "d" "e")}}]
    (doseq [[pages-after errors] [[without-a []]
                                  [without-b ["Resume anchor not found on its page"
                                              "Backfill anchor missing; restarting at page one"]]]]
      (let [{:keys [workspace] :as mailbox} (empty-end-mailbox! "follow-up-page-shift-test" pages 2)]
        (backfill-run! mailbox)
        (scripted-mailbox workspace :archive pages-after)
        (is (= errors (into [] (comp (mapcat :errors) (distinct)) (repeatedly 5 #(backfill-run! mailbox)))))
        (is (true? (:complete? (:cursor (backfill-run! mailbox)))))
        (is (= #{"a" "b" "c" "d" "e"} (set (staged-envelope-ids mailbox))))))))

(deftest mail-deleted-before-any-run-of-a-one-page-budget-stays-found-test
  (let [pages {"1" {:envelopes (envelopes "a" "b") :nextPage "2"}
               "2" {:envelopes (envelopes "c" "d") :nextPage "3"}
               "3" {:envelopes (envelopes "e" "f")}}
        without-a {"1" {:envelopes (envelopes "b" "c") :nextPage "2"}
                   "2" {:envelopes (envelopes "d" "e") :nextPage "3"}
                   "3" {:envelopes (envelopes "f")}}]
    (doseq [runs-before [1 2]]
      (let [{:keys [workspace config-file] :as mailbox} (empty-end-mailbox! "follow-up-one-page-shift-test" pages 2)]
        (spit config-file (pr-str (assoc-in (read-string (slurp config-file)) [:mail :max-pages] 1)))
        (dotimes [_ runs-before] (backfill-run! mailbox))
        (scripted-mailbox workspace :archive without-a)
        (dotimes [_ 8] (backfill-run! mailbox))
        (is (true? (:complete? (:cursor (backfill-run! mailbox)))))
        (is (= #{"a" "b" "c" "d" "e" "f"} (set (staged-envelope-ids mailbox))) (str runs-before))))))

(deftest a-mailbox-renumbered-during-its-backfill-loses-no-mail-test
  (let [numbered (fn [& names]
                   (map-indexed (fn [index name]
                                  {:id (str "bare-" (inc index)) :messageId (str "<" name "@example.invalid>")})
                                names))
        {:keys [workspace backfill-file] :as mailbox}
        (empty-end-mailbox! "follow-up-renumbered-test" {"1" {:envelopes (numbered "a" "b" "c" "d")}} 2)
        first-run (backfill-run! mailbox)]
    (is (= {:resume-envelope-id "bare-2" :resume-message-id "<b@example.invalid>"}
           (select-keys (:cursor first-run) [:resume-envelope-id :resume-message-id])))
    (is (= (:cursor first-run)
           (do (unreadable! workspace :archive "bare-3")
               (dissoc (:cursor (backfill-run! mailbox)) :stopped-envelope-id :stuck-read)))
        "a run that reads nothing keeps both IDs")
    (scripted-mailbox workspace :archive {"1" {:envelopes (numbered "b" "c" "d")}})
    (.delete (java.io.File. (str workspace "/archive-unreadable-bare-3")))
    (dotimes [_ 4] (backfill-run! mailbox))
    (let [{:keys [cursor]} (backfill-run! mailbox)]
      (is (true? (:complete? cursor)))
      (is (not-any? #(contains? cursor %) [:resume-envelope-id :resume-message-id])))
    (is (= (set (map #(str "<" % "@example.invalid>") ["a" "b" "c" "d"]))
           (->> (:collection-id (store/read-state! backfill-file))
                (str workspace "/messages/")
                store/read-messages!
                (map :message-id)
                set)))))

(deftest a-mailbox-renumbered-between-capped-fetches-loses-no-mail-test
  (let [numbered (fn [& names]
                   {"1" {:envelopes (map-indexed (fn [index name]
                                                   {:id (str "bare-" (inc index))
                                                    :messageId (str "<" name "@example.invalid>")})
                                                 names)}})
        {:keys [workspace config-file] :as mailbox}
        (incremental-mailbox! "follow-up-renumbered-fetch-test" (numbered "a" "b" "c" "d" "old")
                              {:incremental-last-message-id "<old@example.invalid>"
                               :incremental-last-sent-at "2026-11-30T00:00:00Z"})
        pair (juxt :incremental-continuation-envelope-id :incremental-continuation-envelope-message-id)]
    (spit config-file (pr-str (assoc-in (read-string (slurp config-file)) [:mail :max-envelopes] 2)))
    (is (= ["bare-2" "<b@example.invalid>"] (pair (:cursor (fetch-at! mailbox "2026-12-05T08:00:00Z")))))
    (scripted-mailbox workspace :archive (numbered "b" "c" "d" "old"))
    (is (= [nil nil] (pair (:cursor (fetch-at! mailbox "2026-12-05T09:00:00Z")))) "the pass restarts")
    (dotimes [_ 2] (fetch-at! mailbox "2026-12-05T10:00:00Z"))
    (is (= [nil nil] (pair (:cursor (fetch-at! mailbox "2026-12-05T11:00:00Z")))))
    (is (= (set (map #(str "<" % "@example.invalid>") ["a" "b" "c" "d"]))
           (set (map :message-id (store/read-messages! (str workspace "/messages/synthetic-collection"))))))))

(deftest numeric-or-repeated-envelope-ids-never-stall-a-backfill-test
  (doseq [[first-page expected chunk-size] [[[{:id 1 :messageId 11} {:id 2 :messageId 12}] ["1" "2" "3"] 1]
                                            [[{:id 1} {:id 2}] ["1" "2" "3"] 1]
                                            [[{:id 1} {:id 2}] ["1" "2" "3"] 2]
                                            [(envelopes "a" "b" "a") ["a" "b" "c"] 2]]]
    (let [mailbox (empty-end-mailbox! "follow-up-odd-ids-test"
                                      {"1" {:envelopes first-page :nextPage "2"}
                                       "2" {:envelopes (if (= 1 (:id (first first-page))) [{:id 3}] (envelopes "c"))}}
                                      chunk-size)
          runs (vec (repeatedly 6 #(backfill-run! mailbox)))]
      (is (= [] (into [] (mapcat :errors) runs)) (pr-str first-page chunk-size))
      (is (true? (:complete? (:cursor (peek runs)))))
      (is (= expected (mapv str (staged-envelope-ids mailbox)))))))

(deftest a-fetch-names-the-format-version-of-an-older-cursor-file-test
  (let [{:keys [backfill-file] :as mailbox}
        (incremental-mailbox! "follow-up-fetch-version-test" {"1" {:envelopes (envelopes "a")}} {})]
    (is (not (contains? (store/read-state! backfill-file) :version)))
    (fetch-at! mailbox "2026-12-15T08:00:00Z")
    (is (= 1 (:version (store/read-state! backfill-file))))))

(deftest a-restart-never-counts-an-id-less-skip-again-on-another-page-test
  (let [{:keys [workspace config-file] :as mailbox}
        (empty-end-mailbox! "follow-up-shifted-idless-skip-test"
                            {"1" {:envelopes (envelopes "one") :errors [{:id nil}] :nextPage "2"}}
                            1)
        before (backfill-chunk! mailbox)]
    (is (= [["Undecodable envelopes skipped" 1]] (:notes before)))
    (serve-pages! workspace {"1" {:envelopes (envelopes "zero") :nextPage "2"}})
    (is (some #{"Backfill anchor missing; restarting at page one"} (:errors (backfill-chunk! mailbox))))
    (set-config! config-file :backfill-chunk-size 200)
    (serve-pages! workspace {"1" {:envelopes (envelopes "zero") :nextPage "2"}
                             "2" {:envelopes (envelopes "one") :errors [{:id nil}]}})
    (is (= [["Undecodable envelopes skipped" 1]] (:notes (backfill-chunk! mailbox))))))

(deftest a-consumed-persistent-collection-stays-consumed-until-the-next-fetch-test
  (let [{:keys [config-file state-file provider-config]}
        (incremental-mailbox! "follow-up-consumed-scan-test" {"1" {:envelopes []}} {})
        fresh-scan? #(:fresh-collection (read-string (with-out-str (cli/main! {:command :scan :config config-file}))))]
    (store/save-state! state-file {:coverage {:complete? true :errors [] :pending-providers [] :consumed? true
                                              :provider-fingerprint (cli/provider-fingerprint provider-config)
                                              :collection-id "synthetic-collection"}})
    (is (= [false false] (vec (repeatedly 2 fresh-scan?))))))

(deftest coverage-is-recorded-one-pending-provider-at-a-time-test
  (let [workspace (fixture/workspace! "follow-up-two-pending-test")
        config-file (str workspace "/config.edn")
        state-file (str workspace "/follow-ups.edn")
        coverage #(select-keys (:coverage (store/read-state! state-file)) [:complete? :pending-providers])]
    (spit config-file (pr-str {:locale-files [] :messages-dir (str workspace "/messages") :state-file state-file}))
    (fixture/configure-mail! config-file {:own-addresses ["owner@example.invalid"]
                                          :providers [{:id :gmail :type :mcp :mailbox "All Mail"}
                                                      {:id :archive :type :mcp :mailbox "All Mail"}]})
    (with-out-str (cli/main! {:command :fetch :config config-file}))
    (doseq [[provider-id expected] [[:gmail {:complete? false :pending-providers [:archive]}]
                                    [:archive {:complete? true :pending-providers []}]]]
      (with-out-str (cli/main! {:command :record-coverage :config config-file :provider-id provider-id :errors []
                                :collection-id (get-in (store/read-state! state-file) [:coverage :collection-id])}))
      (is (= expected (coverage)) (str provider-id)))))
