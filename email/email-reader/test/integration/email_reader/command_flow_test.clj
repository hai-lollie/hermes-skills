(ns email-reader.command-flow-test
  (:require [email-reader.fake-mail :as fake-mail]
            [email-reader.plugin.provider :as provider]
            [email-reader.plugin.providers :as providers]
            [email-reader.workspace :as workspace]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]]))

(defn- command-provider!
  "A command provider whose argv templates run the stand-in CLI in the workspace."
  [workspace search-template]
  (let [cli (fake-mail/fake-mail-command! workspace)]
    (providers/mail-provider {:id :archive-command
                              :type :command
                              :mailbox "All Mail"
                              :timeout-ms 10000
                              :search-command (into [cli] search-template)
                              :read-command [cli "message" "read" "--mailbox" "{mailbox}" "{message-id}"]}
                             {})))

(defn- refusal
  "Run a provider call expected to fail and answer the failure message."
  [call]
  (try
    (call)
    ::answered
    (catch clojure.lang.ExceptionInfo failure
      (ex-message failure))))

(defflow command-search-fills-every-placeholder-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "placeholders become argv values, with no shell in between"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(fake-mail/stage-reply! dir "search-2" {:envelopes [{:id "9"}] :nextPage "3"}))
              :let [mail (command-provider! dir ["envelope" "search" "--mailbox" "{mailbox}" "--sort" "{sort}"
                                                 "--terms" "{query-terms}" "--query" "{query}"
                                                 "--page-token" "{page-token}"])]
              page (flow/invoke #(provider/envelope-page mail ["subject:nfe" "date:30d"] "2" :newest-first))]
             (match? {:envelopes [{:id "9"}] :next-page "3" :gaps []} page)
             (match? true (provider/page-support? mail))
             (match? ["envelope search --mailbox All Mail --sort newest-first --terms subject:nfe date:30d --query {\"query-terms\":[\"subject:nfe\",\"date:30d\"]} --page-token 2"]
                     (flow/invoke #(fake-mail/calls dir)))))

(defflow command-read-retries-a-failed-command-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a command read that fails once is retried under the reader's retry settings"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(do (fake-mail/stage-reply! dir "read-7" {:id "7" :from [{:email "shop@example.invalid"}]})
                                  (fake-mail/stage-failures! dir "read-7" 1)))
              :let [cli (fake-mail/fake-mail-command! dir)
                    mail (providers/mail-provider {:id :archive-command :type :command :mailbox "All Mail"
                                                   :timeout-ms 10000
                                                   :search-command [cli "envelope" "search"]
                                                   :read-command [cli "message" "read" "{message-id}"]}
                                                  {:retry {:attempts 2 :base-delay-ms 1 :max-delay-ms 1}})]
              message (flow/invoke #(provider/read-message mail {:id "7"}))]
             (match? {:id "7"} message)
             (match? 2 (flow/invoke #(count (fake-mail/calls dir))))))

(defflow command-search-first-page-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "the first page numbers itself 1, and blank values drop their option"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(fake-mail/stage-reply! dir "search-1" [{:id "1"}]))
              :let [mail (command-provider! dir ["envelope" "search" "--terms" "{query-terms}"
                                                 "--cursor" "{page-token}" "--page-token" "{page}"])]
              page (flow/invoke #(provider/envelope-page mail [] nil :newest-first))]
             (match? {:envelopes [{:id "1"}] :next-page nil} page)
             (match? ["envelope search --page-token 1"] (flow/invoke #(fake-mail/calls dir)))))

(defflow command-search-keeps-placeholder-text-in-values-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a value that looks like a placeholder is passed literally, never filled again"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(fake-mail/stage-reply! dir "search-2" []))
              :let [mail (command-provider! dir ["envelope" "search" "--terms" "{query-terms}"
                                                 "--page-token" "{page}"])]
              _ (flow/invoke #(provider/envelope-page mail ["subject:{page}"] "2" :newest-first))]
             (match? ["envelope search --terms subject:{page} --page-token 2"]
                     (flow/invoke #(fake-mail/calls dir)))))

(defflow command-search-without-pages-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a search template without a page placeholder cannot continue past one page"
             [dir (flow/get-state :workspace)]
             (match? false (provider/page-support? (command-provider! dir ["envelope" "search"])))))

(defflow command-read-checks-the-message-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a read passes the envelope id and refuses another message"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(fake-mail/stage-reply! dir "read-7" {:id "7" :from {:email "shop@example.invalid"}}))
              _ (flow/invoke #(fake-mail/stage-reply! dir "read-8" {:id "9" :from {:email "shop@example.invalid"}}))
              :let [mail (command-provider! dir ["envelope" "search"])]
              message (flow/invoke #(provider/read-message mail {:id "7"}))
              failure (flow/invoke #(refusal (fn [] (provider/read-message mail {:id "8"}))))]
             (match? {:id "7"} message)
             (match? "Invalid mail message payload" failure)
             (match? ["message read --mailbox All Mail 7" "message read --mailbox All Mail 8"]
                     (flow/invoke #(fake-mail/calls dir)))))

(defflow command-attachments-unsupported-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a command provider without an attachment template refuses attachment reads"
             [dir (flow/get-state :workspace)
              failure (flow/invoke #(refusal (fn [] (provider/attachment-bytes
                                                     (command-provider! dir ["envelope" "search"])
                                                     {:id "7"} "2"))))]
             (match? "Mail provider cannot read attachments" failure)))

(defn- retrying-command-provider!
  "A command provider for the stand-in CLI, retrying a failed command up to three times."
  [workspace]
  (let [cli (fake-mail/fake-mail-command! workspace)]
    (providers/mail-provider {:id :archive-command :type :command :mailbox "All Mail" :timeout-ms 10000
                              :search-command [cli "envelope" "search" "--page-token" "{page-token}"]
                              :read-command [cli "message" "read" "{message-id}"]}
                             {:retry {:attempts 3 :base-delay-ms 1 :max-delay-ms 1}})))

(defn- failure-data
  "Run a provider call expected to fail and answer the failure's data."
  [call]
  (try
    (call)
    ::answered
    (catch clojure.lang.ExceptionInfo failure
      (ex-data failure))))

(defflow command-search-refusing-its-page-token-is-flagged-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a search whose output names a refused page token is flagged and not retried"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(fake-mail/stage-reply! dir "search-zzz" {:error "invalid page token"} 1))
              failure (flow/invoke #(failure-data (fn [] (provider/envelope-page (retrying-command-provider! dir)
                                                                                 [] "zzz" :newest-first))))]
             (match? {:exit 1 :page-token-rejected? true} failure)
             (match? 1 (flow/invoke #(count (fake-mail/calls dir))))))

(defflow command-search-other-token-failure-is-an-outage-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "output naming some other token is an ordinary failure, retried and not flagged"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(fake-mail/stage-reply! dir "search-zzz" {:error "invalid token"} 1))
              failure (flow/invoke #(failure-data (fn [] (provider/envelope-page (retrying-command-provider! dir)
                                                                                 [] "zzz" :newest-first))))]
             (match? {:exit 1} failure)
             (match? false (contains? failure :page-token-rejected?))
             (match? 3 (flow/invoke #(count (fake-mail/calls dir))))))
