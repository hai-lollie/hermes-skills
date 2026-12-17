(ns email-reader.staged-flow-test
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [email-reader.plugin.provider :as provider]
            [email-reader.plugin.providers :as providers]
            [email-reader.workspace :as workspace]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute PosixFilePermissions]))

(def ^:private staged-mail
  {:pages [{:envelopes [{:id "1"} {:id "2"}] :errors [] :nextPage "2"}
           {:envelopes [{:id "3"}] :errors [{:id "4" :error "unreadable"}] :nextPage nil}]
   :reads [{:id "1" :from [{:email "shop@example.invalid"}] :text "One."}
           {:id "3" :from [{:email "shop@example.invalid"}] :text "Three."}]})

(defn- stage!
  "Write the agent's staged MCP output with the given POSIX permissions and answer its path."
  [workspace permissions]
  (let [file (io/file workspace "staged.json")]
    (spit file (json/write-str staged-mail))
    (Files/setPosixFilePermissions (.toPath file) (PosixFilePermissions/fromString permissions))
    (str file)))

(defn- staged-provider
  "The MCP provider reading one staged file."
  [staged-file]
  (providers/mail-provider {:id :assistant-mail :type :mcp :mailbox "All Mail" :staged-file staged-file} {}))

(defn- refusal
  "Run a provider call expected to fail and answer the failure message."
  [call]
  (try
    (call)
    ::answered
    (catch clojure.lang.ExceptionInfo failure
      (ex-message failure))))

(defflow staged-pages-follow-their-tokens-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "staged search pages answer in the order their tokens chain"
             [dir (flow/get-state :workspace)
              :let [mail (staged-provider (stage! dir "rw-------"))]
              first-page (flow/invoke #(provider/envelope-page mail ["ignored"] nil :newest-first))
              second-page (flow/invoke #(provider/envelope-page mail ["ignored"] "2" :newest-first))]
             (match? {:envelopes [{:id "1"} {:id "2"}] :next-page "2" :gaps []} first-page)
             (match? {:envelopes [{:id "3"}] :next-page nil
                      :gaps [{:gap :envelope-unreadable :envelope-id "4"}]}
                     second-page)
             (match? true (provider/page-support? mail))))

(defflow staged-reads-answer-by-envelope-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a staged read answers its envelope, and an unstaged one is refused"
             [dir (flow/get-state :workspace)
              :let [mail (staged-provider (stage! dir "rw-------"))]
              message (flow/invoke #(provider/read-message mail {:id "3"}))
              missing (flow/invoke #(refusal (fn [] (provider/read-message mail {:id "2"}))))
              unstaged-page (flow/invoke #(refusal (fn [] (provider/envelope-page mail [] "9" :newest-first))))]
             (match? {:id "3" :text "Three."} message)
             (match? "Staged message missing" missing)
             (match? "Staged page missing" unstaged-page)))

(defflow staged-file-must-be-private-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a staged file other users can read is refused"
             [dir (flow/get-state :workspace)
              failure (flow/invoke #(refusal (fn [] (provider/envelope-page
                                                     (staged-provider (stage! dir "rw-r--r--")) [] nil :newest-first))))]
             (match? "Staged mail file must be private" failure)))
