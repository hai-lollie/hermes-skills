(ns email-reader.sweep-flow-test
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [email-reader.fake-mail :as fake-mail]
            [email-reader.plugin.sweep :as sweep]
            [email-reader.workspace :as workspace]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute PosixFilePermissions]))

(defn- write-reader-config!
  "Reader config with a himalaya provider on the stand-in CLI and an MCP provider."
  [dir]
  (let [config-file (str dir "/reader/config.edn")]
    (io/make-parents config-file)
    (spit config-file (pr-str {:providers {:proton {:type :himalaya :account "proton" :mailbox "All Mail"}
                                           :assistant {:type :mcp :mailbox "All Mail"}}
                               :himalaya {:command (fake-mail/fake-mail-command! dir) :timeout-ms 10000 :page-size 50}
                               :staging-dir (str dir "/staging")}))
    config-file))

(defn- stage-one-message!
  "Stage one envelope and its read for the stand-in CLI."
  [dir]
  (fake-mail/stage-reply! dir "search-1" {:envelopes [{:id "7"}] :errors [] :nextPage nil})
  (fake-mail/stage-reply! dir "read-7" {:id "7" :from [{:email "shop@example.invalid"}] :text "Synthetic."}))

(defflow sweep-reads-configured-providers-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "configured providers are read; MCP ones wait for staging; unknown ones are gaps"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(stage-one-message! dir))
              swept (flow/invoke #(sweep/read-providers! {:reader-config (write-reader-config! dir)
                                                          :providers [:proton :assistant :missing]
                                                          :query-terms ["date:3d"]
                                                          :max-envelopes 10}
                                                         {}))]
             (match? {:messages [{:provider :proton :envelope-id "7" :text "Synthetic."}]
                      :errors [{:provider :missing :gap :search-failed :error "Mail provider is not configured"}]
                      :coverage []
                      :awaiting-staging [:assistant]}
                     swept)
             (match? ["envelope search --account proton --mailbox All Mail --page-size 50 --sort newest-first --json -- date:3d"
                      "message read --account proton --mailbox All Mail --json 7"]
                     (flow/invoke #(fake-mail/calls dir)))))

(defflow sweep-asks-for-the-requested-sort-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "an oldest-first sweep asks each provider in that order"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(stage-one-message! dir))
              _ (flow/invoke #(sweep/read-providers! {:reader-config (write-reader-config! dir)
                                                      :providers [:proton] :query-terms ["date:3d"]
                                                      :sort :oldest-first :max-envelopes 10}
                                                     {}))]
             (match? "envelope search --account proton --mailbox All Mail --page-size 50 --sort oldest-first --json -- date:3d"
                     (flow/invoke #(first (fake-mail/calls dir))))))

(defflow sweep-without-providers-is-a-gap-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a sweep with no providers reports it instead of reading nothing silently"
             [dir (flow/get-state :workspace)
              swept (flow/invoke #(sweep/read-providers! {:reader-config (write-reader-config! dir)
                                                          :providers [] :query-terms [] :max-envelopes 10}
                                                         {}))]
             (match? {:messages [] :errors [{:gap :providers-not-configured}] :coverage [] :awaiting-staging []} swept)))

(defflow sweep-reads-one-staged-provider-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a staged MCP provider is read from its private file, which is then deleted"
             [dir (flow/get-state :workspace)
              :let [staged (str dir "/assistant.staged.json")]
              _ (flow/invoke #(do (spit staged (json/write-str {:pages [{:envelopes [{:id "3"}] :nextPage nil}]
                                                                 :reads [{:id "3" :from [{:email "shop@example.invalid"}]}]}))
                                  (Files/setPosixFilePermissions (.toPath (io/file staged))
                                                                 (PosixFilePermissions/fromString "rw-------"))))
              swept (flow/invoke #(sweep/read-providers! {:reader-config (write-reader-config! dir)
                                                          :providers [:proton] :query-terms [] :max-envelopes 10}
                                                         {:provider :assistant :staged-file staged}))]
             (match? {:messages [{:provider :assistant :envelope-id "3"}] :errors [] :coverage [] :awaiting-staging []} swept)
             (match? false (flow/invoke #(.exists (io/file staged))))
             (match? [] (flow/invoke #(fake-mail/calls dir)))))

(defflow sweep-deletes-a-refused-staged-file-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a staged file others can read is a gap and is still deleted"
             [dir (flow/get-state :workspace)
              :let [staged (str dir "/assistant.staged.json")]
              _ (flow/invoke #(do (spit staged (json/write-str {:pages [] :reads []}))
                                  (Files/setPosixFilePermissions (.toPath (io/file staged))
                                                                 (PosixFilePermissions/fromString "rw-r--r--"))))
              swept (flow/invoke #(sweep/read-providers! {:reader-config (write-reader-config! dir)
                                                          :providers [] :query-terms [] :max-envelopes 10}
                                                         {:provider :assistant :staged-file staged}))]
             (match? {:messages []
                      :errors [{:provider :assistant :gap :search-failed :error "Staged mail file must be private"}]}
                     swept)
             (match? false (flow/invoke #(.exists (io/file staged))))))

(defflow sweep-separates-caps-from-errors-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a reached cap is coverage, while unreadable mail is an error"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(do (fake-mail/stage-reply! dir "search-1" {:envelopes [{:id "7"} {:id "8"} {:id "9"}]
                                                                          :errors [] :nextPage "2"})
                                  (fake-mail/stage-reply! dir "read-7" {:id "7" :from [{:email "shop@example.invalid"}]})
                                  (fake-mail/stage-reply! dir "read-8" {:id "other" :from [{:email "shop@example.invalid"}]})))
              swept (flow/invoke #(sweep/read-providers! {:reader-config (write-reader-config! dir)
                                                          :providers [:proton] :query-terms [] :max-envelopes 2}
                                                         {}))]
             (match? {:messages [{:envelope-id "7"}]
                      :errors [{:provider :proton :gap :message-unreadable :envelope-id "8"}]
                      :coverage [{:provider :proton :gap :envelope-cap-reached}]}
                     swept)))

(defflow sweep-reports-pagination-failures-as-errors-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a provider that repeats a page token is an error, not a coverage note"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(do (fake-mail/stage-reply! dir "search-1" {:envelopes [{:id "7"}] :errors [] :nextPage "1"})
                                  (fake-mail/stage-reply! dir "read-7" {:id "7" :from [{:email "shop@example.invalid"}]})))
              swept (flow/invoke #(sweep/read-providers! {:reader-config (write-reader-config! dir)
                                                          :providers [:proton] :query-terms [] :max-envelopes 10}
                                                         {}))]
             (match? {:errors [{:provider :proton :gap :page-token-repeated}] :coverage []} swept)))

(defflow sweep-deletes-staged-mail-when-config-is-unreadable-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a malformed reader config is refused and the staged mail is still deleted"
             [dir (flow/get-state :workspace)
              :let [staged (str dir "/assistant.staged.json")
                    broken-config (str dir "/broken.edn")]
              _ (flow/invoke #(do (spit staged "{}") (spit broken-config "{:providers")))
              failure (flow/invoke #(try
                                      (sweep/read-providers! {:reader-config broken-config :providers []}
                                                             {:provider :assistant :staged-file staged})
                                      ::answered
                                      (catch Exception _ ::refused)))]
             (match? ::refused failure)
             (match? false (flow/invoke #(.exists (io/file staged))))))

(defflow sweep-reports-staged-mail-it-could-not-delete-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "staged mail left on disk is reported as an error"
             [dir (flow/get-state :workspace)
              :let [staging (str dir "/locked")
                    staged (str staging "/assistant.staged.json")]
              _ (flow/invoke #(do (io/make-parents staged)
                                  (spit staged (json/write-str {:pages [{:envelopes [] :nextPage nil}] :reads []}))
                                  (Files/setPosixFilePermissions (.toPath (io/file staged))
                                                                 (PosixFilePermissions/fromString "rw-------"))
                                  (Files/setPosixFilePermissions (.toPath (io/file staging))
                                                                 (PosixFilePermissions/fromString "r-x------"))))
              swept (flow/invoke #(sweep/read-providers! {:reader-config (write-reader-config! dir)
                                                          :providers [] :query-terms [] :max-envelopes 10}
                                                         {:provider :assistant :staged-file staged}))]
             (match? {:errors [{:provider :assistant :gap :staged-file-kept}]} swept)))

(defflow sweep-keeps-the-cleanup-warning-when-config-fails-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "an unreadable config and an undeletable staged file are both reported"
             [dir (flow/get-state :workspace)
              :let [staging (str dir "/locked")
                    staged (str staging "/assistant.staged.json")
                    broken-config (str dir "/broken.edn")]
              _ (flow/invoke #(do (io/make-parents staged)
                                  (spit staged "{}")
                                  (spit broken-config "{:providers")
                                  (Files/setPosixFilePermissions (.toPath (io/file staging))
                                                                 (PosixFilePermissions/fromString "r-x------"))))
              failure (flow/invoke #(try
                                      (sweep/read-providers! {:reader-config broken-config :providers []}
                                                             {:provider :assistant :staged-file staged})
                                      nil
                                      (catch clojure.lang.ExceptionInfo failure
                                        {:message (ex-message failure)
                                         :gaps (:gaps (ex-data failure))
                                         :cause? (some? (ex-cause failure))})))]
             (match? {:message "Mail sweep failed"
                      :gaps [{:provider :assistant :gap :staged-file-kept}]
                      :cause? true}
                     failure)))
