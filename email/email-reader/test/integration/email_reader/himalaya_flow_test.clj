(ns email-reader.himalaya-flow-test
  (:require [email-reader.fake-mail :as fake-mail]
            [email-reader.plugin.provider :as provider]
            [email-reader.plugin.providers :as providers]
            [email-reader.workspace :as workspace]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]]))

(def ^:private descriptor {:id :proton :type :himalaya :account "proton" :mailbox "All Mail"})

(def ^:private sent-message
  {:id "7" :messageId "<seven@example.invalid>" :from [{:email "shop@example.invalid"}]})

(defn- proton!
  "A himalaya provider for the descriptor, backed by the stand-in CLI in the workspace."
  [workspace]
  (providers/mail-provider descriptor {:himalaya {:command (fake-mail/fake-mail-command! workspace)
                                                  :timeout-ms 10000
                                                  :page-size 50}}))

(defn- refusal
  "Run a provider call expected to fail and answer the failure message."
  [call]
  (try
    (call)
    ::answered
    (catch clojure.lang.ExceptionInfo failure
      (ex-message failure))))

(defflow envelope-page-asks-himalaya-for-one-sorted-page-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a later page passes its token and the query after the option list"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(fake-mail/stage-reply! dir "search-2"
                                                      {:envelopes [{:id "41"} {:id "42"}]
                                                       :errors [] :nextPage "3" :total 9}))
              page (flow/invoke #(provider/envelope-page (proton! dir) ["subject:nfe" "date:30d"] "2" :newest-first))]
             (match? {:envelopes [{:id "41"} {:id "42"}] :next-page "3" :gaps []} page)
             (match? ["envelope search --account proton --mailbox All Mail --page-size 50 --sort newest-first --json --page-token 2 -- subject:nfe date:30d"]
                     (flow/invoke #(fake-mail/calls dir)))))

(defflow envelope-page-asks-for-the-requested-sort-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "an oldest-first page passes that sort to himalaya"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(fake-mail/stage-reply! dir "search-1" {:envelopes [{:id "1"}] :errors [] :nextPage nil}))
              page (flow/invoke #(provider/envelope-page (proton! dir) ["date:90d"] nil :oldest-first))]
             (match? {:envelopes [{:id "1"}]} page)
             (match? ["envelope search --account proton --mailbox All Mail --page-size 50 --sort oldest-first --json -- date:90d"]
                     (flow/invoke #(fake-mail/calls dir)))))

(defflow envelope-page-reports-unlistable-envelopes-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a partial listing (exit 3) keeps its envelopes and names the ones it could not list"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(fake-mail/stage-reply! dir "search-1"
                                                      {:envelopes [{:id "1"}]
                                                       :errors [{:id "2" :code nil :error "unreadable" :sources []}]
                                                       :nextPage nil :total 2}
                                                      3))
              page (flow/invoke #(provider/envelope-page (proton! dir) ["subject:nfe"] nil :newest-first))]
             (match? {:envelopes [{:id "1"}]
                      :next-page nil
                      :gaps [{:gap :envelope-unreadable :envelope-id "2"}]}
                     page)
             (match? ["envelope search --account proton --mailbox All Mail --page-size 50 --sort newest-first --json -- subject:nfe"]
                     (flow/invoke #(fake-mail/calls dir)))))

(defflow envelope-page-refuses-a-malformed-listing-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a listing without an envelope array is refused"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(fake-mail/stage-reply! dir "search-1" {:unexpected true}))
              failure (flow/invoke #(refusal (fn [] (provider/envelope-page (proton! dir) [] nil :newest-first))))]
             (match? "Invalid mail search payload" failure)))

(defflow read-message-leaves-flags-alone-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a read answers the message for the envelope without marking it seen"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(fake-mail/stage-reply! dir "read-7"
                                                      {:id "7" :messageId "<seven@example.invalid>"
                                                       :from [{:name nil :email "shop@example.invalid"}]
                                                       :text "Synthetic body."}))
              message (flow/invoke #(provider/read-message (proton! dir) {:id "7" :messageId "<seven@example.invalid>"}))]
             (match? {:id "7" :text "Synthetic body."} message)
             (match? ["message read --account proton --mailbox All Mail --json 7"]
                     (flow/invoke #(fake-mail/calls dir)))))

(defflow mark-read-adds-the-seen-flag-to-the-same-message-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "the envelope is re-read to confirm its identity, then only the seen flag is added"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(fake-mail/stage-reply! dir "read-7" sent-message))
              _ (flow/invoke #(fake-mail/stage-reply! dir "flag" {:errors []}))
              _ (flow/invoke #(provider/mark-read! (proton! dir) sent-message))]
             (match? ["message read --account proton --mailbox All Mail --json 7"
                      "flag add --account proton --mailbox All Mail --flag seen --json 7"]
                     (flow/invoke #(fake-mail/calls dir)))))

(defflow mark-read-leaves-a-renumbered-envelope-alone-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "an id that now holds another message is never flagged"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(fake-mail/stage-reply! dir "read-7"
                                                      (assoc sent-message :messageId "<other@example.invalid>")))
              failure (flow/invoke #(refusal (fn [] (provider/mark-read! (proton! dir) sent-message))))]
             (match? "Invalid mail message payload" failure)
             (match? ["message read --account proton --mailbox All Mail --json 7"]
                     (flow/invoke #(fake-mail/calls dir)))))

(defflow mark-read-reports-a-refused-flag-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a flag himalaya could not add fails the call"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(fake-mail/stage-reply! dir "read-7" sent-message))
              _ (flow/invoke #(fake-mail/stage-reply! dir "flag" {:errors [{:id "7"}]} 3))
              failure (flow/invoke #(refusal (fn [] (provider/mark-read! (proton! dir) sent-message))))]
             (match? "Mail command failed" failure)))

(defflow mark-read-refuses-a-message-it-cannot-identify-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "without a Message-ID on both sides nothing is flagged"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(fake-mail/stage-reply! dir "read-7" (dissoc sent-message :messageId)))
              unsent (flow/invoke #(refusal (fn [] (provider/mark-read! (proton! dir) sent-message))))
              unnamed (flow/invoke #(refusal (fn [] (provider/mark-read! (proton! dir) {:id "7"}))))]
             (match? "Cannot confirm the message identity" unsent)
             (match? "Cannot confirm the message identity" unnamed)
             (match? ["message read --account proton --mailbox All Mail --json 7"
                      "message read --account proton --mailbox All Mail --json 7"]
                     (flow/invoke #(fake-mail/calls dir)))))

(defflow read-message-refuses-another-message-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a read whose identity differs from its envelope is refused"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(fake-mail/stage-reply! dir "read-7"
                                                      {:id "7" :messageId "<other@example.invalid>"
                                                       :from [{:email "shop@example.invalid"}]}))
              failure (flow/invoke #(refusal (fn [] (provider/read-message (proton! dir)
                                                                           {:id "7" :messageId "<seven@example.invalid>"}))))]
             (match? "Invalid mail message payload" failure)))

(defflow attachment-bytes-decode-the-part-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "an attachment answers its decoded bytes"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(fake-mail/stage-reply! dir "attachment"
                                                      {:id "2" :mime "application/pdf" :filename "synthetic.pdf"
                                                       :size 5 :data "JVBERi0="}))
              content (flow/invoke #(String. ^bytes (provider/attachment-bytes (proton! dir) {:id "7"} "2") "UTF-8"))]
             (match? "%PDF-" content)
             (match? ["attachment download --account proton --mailbox All Mail --stdout --json 7 2"]
                     (flow/invoke #(fake-mail/calls dir)))))

(defn- retrying-proton!
  "A himalaya provider retrying a failed command, up to three attempts, with 1 ms waits."
  [workspace]
  (providers/mail-provider descriptor {:himalaya {:command (fake-mail/fake-mail-command! workspace)
                                                  :timeout-ms 10000
                                                  :page-size 50}
                                       :retry {:attempts 3 :base-delay-ms 1 :max-delay-ms 1}}))

(def ^:private seven
  "A synthetic message read for envelope 7."
  {:id "7" :messageId "<seven@example.invalid>" :from [{:email "shop@example.invalid"}] :text "Synthetic body."})

(defflow read-message-retries-a-dropped-connection-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a read that fails twice is retried and answers the message on the third attempt"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(do (fake-mail/stage-reply! dir "read-7" seven)
                                  (fake-mail/stage-failures! dir "read-7" 2)))
              message (flow/invoke #(provider/read-message (retrying-proton! dir) {:id "7"}))]
             (match? {:id "7" :text "Synthetic body."} message)
             (match? 3 (flow/invoke #(count (fake-mail/calls dir))))))

(defflow read-message-gives-up-after-the-last-attempt-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a read still failing on the last attempt is reported as a failed command"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(do (fake-mail/stage-reply! dir "read-7" seven)
                                  (fake-mail/stage-failures! dir "read-7" 5)))
              failure (flow/invoke #(refusal (fn [] (provider/read-message (retrying-proton! dir) {:id "7"}))))]
             (match? "Mail command failed" failure)
             (match? 3 (flow/invoke #(count (fake-mail/calls dir))))))

(defflow envelope-page-retries-a-dropped-connection-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a search that fails once is retried"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(do (fake-mail/stage-reply! dir "search-1" {:envelopes [{:id "7"}] :errors [] :nextPage nil})
                                  (fake-mail/stage-failures! dir "search-1" 1)))
              page (flow/invoke #(provider/envelope-page (retrying-proton! dir) ["subject:nfe"] nil :newest-first))]
             (match? {:envelopes [{:id "7"}]} page)
             (match? 2 (flow/invoke #(count (fake-mail/calls dir))))))

(defflow refused-payloads-are-not-retried-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a payload refusal is final, because asking again answers the same payload"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(fake-mail/stage-reply! dir "search-1" {:unexpected true}))
              failure (flow/invoke #(refusal (fn [] (provider/envelope-page (retrying-proton! dir) [] nil :newest-first))))]
             (match? "Invalid mail search payload" failure)
             (match? 1 (flow/invoke #(count (fake-mail/calls dir))))))

(defflow no-retry-policy-means-one-attempt-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "without :retry settings a failed command is reported after one attempt"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(do (fake-mail/stage-reply! dir "read-7" seven)
                                  (fake-mail/stage-failures! dir "read-7" 1)))
              failure (flow/invoke #(refusal (fn [] (provider/read-message (proton! dir) {:id "7"}))))]
             (match? "Mail command failed" failure)
             (match? 1 (flow/invoke #(count (fake-mail/calls dir))))))

(defn- failure-data
  "Run a provider call expected to fail and answer the failure's message and data."
  [call]
  (try
    (call)
    ::answered
    (catch clojure.lang.ExceptionInfo failure
      (assoc (ex-data failure) :message (ex-message failure)))))

(def ^:private invalid-page-token
  "Himalaya's JSON answer, exit 1 with empty stderr, for a page token it does not know."
  {:envelopes [] :nextPage nil :code "page-token-invalid"
   :error "Invalid page token `zzz`: pass a `nextPage` value as printed"})

(defflow refused-page-token-is-flagged-and-not-retried-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "himalaya's page-token-invalid code marks the failure, and asking again cannot help"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(fake-mail/stage-reply! dir "search-zzz" invalid-page-token 1))
              failure (flow/invoke #(failure-data (fn [] (provider/envelope-page (retrying-proton! dir) [] "zzz"
                                                                                 :newest-first))))]
             (match? {:message "Mail command failed" :exit 1 :page-token-rejected? true} failure)
             (match? 1 (flow/invoke #(count (fake-mail/calls dir))))))

(defflow other-search-failures-are-outages-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a failed search with another error code, or no JSON at all, is retried and not flagged"
             [dir (flow/get-state :workspace)
              _ (flow/invoke #(fake-mail/stage-reply! dir "search-7" (assoc invalid-page-token :code "imap-error") 1))
              failure (flow/invoke #(failure-data (fn [] (provider/envelope-page (retrying-proton! dir) [] "7"
                                                                                 :newest-first))))
              _ (flow/invoke #(do (spit (str dir "/search-8.json") "not json")
                                  (spit (str dir "/search-8.exit") "1")))
              unparsable (flow/invoke #(failure-data (fn [] (provider/envelope-page (proton! dir) [] "8"
                                                                                    :newest-first))))]
             (match? false (contains? failure :page-token-rejected?))
             (match? 4 (flow/invoke #(count (fake-mail/calls dir))))
             (match? {:message "Mail command failed" :exit 1} unparsable)
             (match? false (contains? unparsable :page-token-rejected?))))
