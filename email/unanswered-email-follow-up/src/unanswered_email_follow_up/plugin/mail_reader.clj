(ns unanswered-email-follow-up.plugin.mail-reader
  (:require [clojure.string :as str]
            [email-reader.plugin.config :as reader-config]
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

(defn- envelope-message-id
  "The RFC Message-ID a provider envelope names, if any."
  [envelope]
  (some #(when (and (string? %) (not (str/blank? %))) %)
        [(:messageId envelope) (:message-id envelope)]))

(defn- failure-recording!
  "A provider that remembers the RFC Message-ID of each envelope whose read fails."
  [mail failures]
  (reify provider/MailProvider
    (envelope-page [_ query-terms page-token sort]
      (provider/envelope-page mail query-terms page-token sort))
    (read-message [_ envelope]
      (try
        (provider/read-message mail envelope)
        (catch Exception failure
          (swap! failures conj (envelope-message-id envelope))
          (throw failure))))
    (attachment-bytes [_ envelope attachment-id]
      (provider/attachment-bytes mail envelope attachment-id))
    (page-support? [_]
      (provider/page-support? mail))))

(defn mailbox-mail!
  "Read one mailbox through email-reader as follow-up messages and coverage errors."
  [{:keys [descriptor provider]} search own-addresses]
  (try
    (let [failures (atom [])
          collected (mailbox/collect! (failure-recording! provider failures) descriptor search)
          stopped? (true? (:stopped-at-unreadable? collected))]
      (cond-> {:messages (mapv #(mail/follow-up-message % own-addresses) (:messages collected))
               :errors (mapv mail/coverage-error (:gaps collected))
               :resume (:resume collected)
               :anchor-reached? (true? (:anchor-reached? collected))
               :history-exhausted? (true? (:history-exhausted? collected))
               :stopped-at-unreadable? stopped?}
        (and stopped? (peek @failures)) (assoc :stop-message-id (peek @failures))))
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
