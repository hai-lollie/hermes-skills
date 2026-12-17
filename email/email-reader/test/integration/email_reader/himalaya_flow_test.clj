(ns email-reader.himalaya-flow-test
  (:require [email-reader.fake-mail :as fake-mail]
            [email-reader.plugin.provider :as provider]
            [email-reader.plugin.providers :as providers]
            [email-reader.workspace :as workspace]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]]))

(def ^:private descriptor {:id :proton :type :himalaya :account "proton" :mailbox "All Mail"})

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
              page (flow/invoke #(provider/envelope-page (proton! dir) ["subject:nfe" "date:30d"] "2"))]
             (match? {:envelopes [{:id "41"} {:id "42"}] :next-page "3" :gaps []} page)
             (match? ["envelope search --account proton --mailbox All Mail --page-size 50 --sort newest-first --json --page-token 2 -- subject:nfe date:30d"]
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
              page (flow/invoke #(provider/envelope-page (proton! dir) ["subject:nfe"] nil))]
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
              failure (flow/invoke #(refusal (fn [] (provider/envelope-page (proton! dir) [] nil))))]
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
