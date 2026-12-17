(ns email-reader.cli-flow-test
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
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

(defn- write-config!
  "Reader config for the workspace: a himalaya provider on the stand-in CLI and an MCP provider."
  [dir]
  (spit (io/file dir "config.edn")
        (pr-str {:providers {:proton {:type :himalaya :account "proton" :mailbox "All Mail"}
                             :assistant-mail {:type :mcp :mailbox "All Mail"}}
                 :himalaya {:command (fake-mail/fake-mail-command! dir) :timeout-ms 10000 :page-size 50}
                 :staging-dir (str dir "/staging")}))
  (str (io/file dir "config.edn")))

(defn- quietly
  "Run a command, discarding its printed summary, and answer its result."
  [command]
  (binding [*out* (java.io.StringWriter.)]
    (command)))

(defflow collect-writes-private-canonical-messages-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "collect writes canonical messages to a private file and answers only counts"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(fake-mail/stage-reply! dir "search-1" {:envelopes [{:id "7"}] :errors [] :nextPage nil}))
              _ (flow/invoke #(fake-mail/stage-reply! dir "read-7" {:id "7" :from [{:email "shop@example.invalid"}]
                                                                     :date "2026-12-01T12:00:00Z" :text "Synthetic."}))
              summary (flow/invoke #(quietly (fn [] (cli/main! {:command :collect :config (write-config! dir)
                                                                 :provider :proton :query-terms ["subject:nfe"]}))))]
             (match? {:provider :proton :messages 1 :gaps [] :resume nil :history-exhausted? true} summary)
             (match? "rw-------" (flow/invoke #(permissions (:output summary))))
             (match? "rwx------" (flow/invoke #(permissions (str dir "/staging"))))
             (match? {:messages [{:provider "proton" :envelope-id "7" :text "Synthetic."}]
                      :gaps [] :resume nil :history-exhausted? true}
                     (flow/invoke #(json/read-str (slurp (:output summary)) :key-fn keyword)))
             (match? ["envelope search --account proton --mailbox All Mail --page-size 50 --sort newest-first --json -- subject:nfe"
                      "message read --account proton --mailbox All Mail --json 7"]
                     (flow/invoke #(fake-mail/calls dir)))))

(defflow collect-consumes-staged-mcp-output-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "staged MCP output becomes canonical messages and the staged file is removed"
             [dir (flow/get-state :workspace)
              :let [staged (str dir "/staged.json")]
              _ (flow/invoke #(do (spit staged (json/write-str {:pages [{:envelopes [{:id "3"}] :nextPage nil}]
                                                                 :reads [{:id "3" :from [{:email "shop@example.invalid"}]}]}))
                                  (Files/setPosixFilePermissions (.toPath (io/file staged))
                                                                 (PosixFilePermissions/fromString "rw-------"))))
              summary (flow/invoke #(quietly (fn [] (cli/main! {:command :collect :config (write-config! dir)
                                                                 :provider :assistant-mail :staged-file staged}))))]
             (match? {:provider :assistant-mail :messages 1 :history-exhausted? true} summary)
             (match? false (flow/invoke #(.exists (io/file staged))))))

(defflow collect-removes-a-refused-staged-file-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a shared staged file is refused as a search gap and still removed"
             [dir (flow/get-state :workspace)
              :let [staged (str dir "/staged.json")]
              _ (flow/invoke #(spit staged (json/write-str {:pages [] :reads []})))
              summary (flow/invoke #(quietly (fn [] (cli/main! {:command :collect :config (write-config! dir)
                                                                 :provider :assistant-mail :staged-file staged}))))]
             (match? {:messages 0 :gaps [{:gap :search-failed :error "Staged mail file must be private"}]
                      :history-exhausted? false}
                     summary)
             (match? false (flow/invoke #(.exists (io/file staged))))))
