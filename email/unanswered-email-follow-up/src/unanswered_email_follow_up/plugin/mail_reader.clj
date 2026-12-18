(ns unanswered-email-follow-up.plugin.mail-reader
  (:require [email-reader.plugin.config :as reader-config]
            [email-reader.plugin.mailbox :as mailbox]
            [email-reader.plugin.provider :as provider]
            [unanswered-email-follow-up.logic.mail :as mail]))

(defn- pageable?
  "True when a mailbox can resume a search past its first page without staging."
  [descriptor mail-provider]
  (and (not= :mcp (:type descriptor))
       (provider/page-support? mail-provider)))

(defn mail-providers!
  "Resolve each configured provider ID to its reader descriptor and implementation."
  [{:keys [reader-config providers]}]
  (let [settings (reader-config/settings! reader-config)]
    (mapv (fn [provider-id]
            (let [{:keys [descriptor provider]} (reader-config/configured-provider settings provider-id)]
              {:descriptor (assoc descriptor :pageable? (pageable? descriptor provider))
               :provider provider}))
          providers)))

(defn mailbox-mail!
  "Read one mailbox through email-reader as follow-up messages and coverage errors."
  [{:keys [descriptor provider]} search own-addresses]
  (try
    (let [collected (mailbox/collect! provider descriptor search)]
      {:messages (mapv #(mail/follow-up-message % own-addresses) (:messages collected))
       :errors (mapv mail/coverage-error (:gaps collected))
       :resume (:resume collected)
       :anchor-reached? (true? (:anchor-reached? collected))
       :history-exhausted? (true? (:history-exhausted? collected))
       :stopped-at-unreadable? (true? (:stopped-at-unreadable? collected))})
    (catch Exception failure
      {:messages []
       :errors [(mail/coverage-error {:provider (:id descriptor) :gap :search-failed
                                      :error (ex-message failure)})]
       :resume nil
       :anchor-reached? false
       :history-exhausted? false})))

(defn staged-mail!
  "Read one provider's staged MCP file through email-reader, leaving the file to the caller."
  [{:keys [reader-config max-envelopes max-pages]} provider-id staged-file own-addresses]
  (let [settings (assoc-in (reader-config/settings! reader-config)
                           [:providers provider-id :staged-file] staged-file)
        staged (mailbox-mail! (reader-config/configured-provider settings provider-id)
                              {:query-terms [] :sort :newest-first
                               :max-envelopes max-envelopes :max-pages max-pages}
                              own-addresses)]
    (select-keys staged [:messages :errors])))
