(ns email-reader.cli-flow-test
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [email-reader.fake-mail :as fake-mail]
            [email-reader.plugin.cli :as cli]
            [email-reader.workspace :as workspace]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files LinkOption]
           [java.nio.file.attribute PosixFilePermissions]))

(defn- permissions
  "The POSIX permission string of a file."
  [path]
  (PosixFilePermissions/toString (Files/getPosixFilePermissions (.toPath (io/file path))
                                                                (make-array LinkOption 0))))

(defn- set-permissions!
  "Give a file exactly these POSIX permissions."
  [path permission-string]
  (Files/setPosixFilePermissions (.toPath (io/file path)) (PosixFilePermissions/fromString permission-string)))

(defn- write-config!
  "Reader config for the workspace: a himalaya provider on the stand-in CLI and an MCP provider."
  [dir]
  (spit (io/file dir "config.edn")
        (pr-str {:providers {:proton {:type :himalaya :account "proton" :mailbox "All Mail"}
                             :assistant-mail {:type :mcp :mailbox "All Mail"}}
                 :himalaya {:command (fake-mail/fake-mail-command! dir) :timeout-ms 10000 :page-size 50}
                 :staging-dir (str dir "/staging")}))
  (str (io/file dir "config.edn")))

(defn- printed
  "Run a command and answer its result together with everything it printed."
  [command]
  (let [out (java.io.StringWriter.)
        result (binding [*out* out] (command))]
    {:result result :printed (str out)}))

(defn- stage-one-message!
  "Stage one listed envelope and its read for the stand-in CLI."
  [dir]
  (fake-mail/stage-reply! dir "search-1" {:envelopes [{:id "7"}] :errors [] :nextPage nil})
  (fake-mail/stage-reply! dir "read-7" {:id "7" :from [{:email "shop@example.invalid"}]
                                        :date "2026-12-01T12:00:00Z" :text "Synthetic."}))

(defn- refusal
  "Run a command expected to fail and answer the failure message."
  [command]
  (try
    (binding [*out* (java.io.StringWriter.)] (command))
    ::answered
    (catch clojure.lang.ExceptionInfo failure
      (ex-message failure))))

(defflow collect-writes-private-canonical-messages-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "collect writes canonical messages to a private file and prints only counts"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(stage-one-message! dir))
              {summary :result printed :printed}
              (flow/invoke #(printed (fn [] (cli/main! {:command :collect :config (write-config! dir)
                                                         :provider :proton :query-terms ["subject:nfe"]}))))]
             (match? {:provider :proton :messages 1 :gaps [] :resume nil :history-exhausted? true} summary)
             (match? true (str/includes? printed ":messages 1"))
             (match? false (or (str/includes? printed "shop@example.invalid") (str/includes? printed "Synthetic.")))
             (match? "rw-------" (flow/invoke #(permissions (:output summary))))
             (match? "rwx------" (flow/invoke #(permissions (str dir "/staging"))))
             (match? {:messages [{:provider "proton" :envelope-id "7" :text "Synthetic."}]
                      :gaps [] :resume nil :history-exhausted? true}
                     (flow/invoke #(json/read-str (slurp (:output summary)) :key-fn keyword)))
             (match? ["envelope search --account proton --mailbox All Mail --page-size 50 --sort newest-first --json -- subject:nfe"
                      "message read --account proton --mailbox All Mail --json 7"]
                     (flow/invoke #(fake-mail/calls dir)))))

(defflow collect-asks-for-the-requested-sort-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "collect passes :sort to the provider"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(stage-one-message! dir))
              _ (flow/invoke #(printed (fn [] (cli/main! {:command :collect :config (write-config! dir)
                                                          :provider :proton :query-terms ["subject:nfe"]
                                                          :sort :oldest-first}))))]
             (match? "envelope search --account proton --mailbox All Mail --page-size 50 --sort oldest-first --json -- subject:nfe"
                     (flow/invoke #(first (fake-mail/calls dir))))))

(defflow collect-resumes-after-a-message-id-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "collect passes :after-message-id to the walk"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(do (fake-mail/stage-reply! dir "search-1" {:envelopes [{:id "6" :messageId "<six@example.invalid>"}
                                                                                     {:id "7" :messageId "<seven@example.invalid>"}]
                                                                          :errors [] :nextPage nil})
                                  (fake-mail/stage-reply! dir "read-7" {:id "7" :from [{:email "shop@example.invalid"}]})))
              {summary :result} (flow/invoke #(printed (fn [] (cli/main! {:command :collect :config (write-config! dir)
                                                                          :provider :proton
                                                                          :after-message-id "<six@example.invalid>"}))))]
             (match? {:messages 1 :gaps []} summary)))

(defflow collect-stops-before-a-message-id-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "collect passes :until-message-id and reports the anchor reached"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(do (fake-mail/stage-reply! dir "search-1" {:envelopes [{:id "7" :messageId "<seven@example.invalid>"}
                                                                                     {:id "6" :messageId "<six@example.invalid>"}]
                                                                          :errors [] :nextPage "2"})
                                  (fake-mail/stage-reply! dir "read-7" {:id "7" :from [{:email "shop@example.invalid"}]})))
              {summary :result} (flow/invoke #(printed (fn [] (cli/main! {:command :collect :config (write-config! dir)
                                                                          :provider :proton
                                                                          :until-message-id "<six@example.invalid>"}))))]
             (match? {:messages 1 :gaps [] :anchor-reached? true} summary)))

(defflow collect-names-a-bare-output-inside-staging-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a bare output name is written inside the private staging directory"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(stage-one-message! dir))
              {summary :result} (flow/invoke #(printed (fn [] (cli/main! {:command :collect :config (write-config! dir)
                                                                           :provider :proton :output "picked.json"}))))]
             (match? (str dir "/staging/picked.json") (:output summary))
             (match? "rw-------" (flow/invoke #(permissions (str dir "/staging/picked.json"))))))

(defflow collect-consumes-staged-mcp-output-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "staged MCP output becomes canonical messages and the staged file is removed"
             [dir (flow/get-state :workspace)
              :let [staged (str dir "/staged.json")]
              _ (flow/invoke #(do (spit staged (json/write-str {:pages [{:envelopes [{:id "3"}] :nextPage nil}]
                                                                 :reads [{:id "3" :from [{:email "shop@example.invalid"}]}]}))
                                  (set-permissions! staged "rw-------")))
              {summary :result} (flow/invoke #(printed (fn [] (cli/main! {:command :collect :config (write-config! dir)
                                                                           :provider :assistant-mail :staged-file staged}))))]
             (match? {:provider :assistant-mail :messages 1 :history-exhausted? true} summary)
             (match? false (flow/invoke #(.exists (io/file staged))))))

(defflow collect-removes-a-refused-staged-file-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a shared staged file is refused as a search gap and still removed"
             [dir (flow/get-state :workspace)
              :let [staged (str dir "/staged.json")]
              _ (flow/invoke #(do (spit staged (json/write-str {:pages [] :reads []}))
                                  (set-permissions! staged "rw-r--r--")))
              {summary :result} (flow/invoke #(printed (fn [] (cli/main! {:command :collect :config (write-config! dir)
                                                                           :provider :assistant-mail :staged-file staged}))))]
             (match? {:messages 0 :gaps [{:gap :search-failed :error "Staged mail file must be private"}]
                      :history-exhausted? false}
                     summary)
             (match? false (flow/invoke #(.exists (io/file staged))))))

(defflow collect-refuses-to-write-over-its-staged-input-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "an output that names the staged input is refused before writing, and the input is removed"
             [dir (flow/get-state :workspace)
              :let [staged (str dir "/staging/staged.json")]
              _ (flow/invoke #(do (io/make-parents staged)
                                  (spit staged (json/write-str {:pages [] :reads []}))
                                  (set-permissions! staged "rw-------")))
              failure (flow/invoke #(refusal (fn [] (cli/main! {:command :collect :config (write-config! dir)
                                                                 :provider :assistant-mail :staged-file staged
                                                                 :output "staged.json"}))))]
             (match? "Output must differ from the staged file" failure)
             (match? false (flow/invoke #(.exists (io/file staged))))))
