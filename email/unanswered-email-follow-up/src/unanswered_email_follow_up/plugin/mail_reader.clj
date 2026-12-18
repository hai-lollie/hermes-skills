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

(defn- hiding!
  "A listing without the first envelope of each hidden identity, consuming that identity."
  [listing hidden]
  (if (empty? @hidden)
    listing
    (update listing :envelopes
            (fn [envelopes]
              (into []
                    (remove (fn [envelope]
                              (let [identity (mail/read-identity envelope)]
                                (when (contains? @hidden identity)
                                  (swap! hidden disj identity)
                                  true))))
                    envelopes)))))

(defn- attempt-recording!
  "A provider that records listed pages and read attempts and hides skipped reads."
  [mail attempts hidden pages]
  (reify provider/MailProvider
    (envelope-page [_ query-terms page-token sort]
      (swap! pages conj page-token)
      (hiding! (provider/envelope-page mail query-terms page-token sort) hidden))
    (read-message [_ envelope]
      (let [attempt {:identity (mail/read-identity envelope) :message-id (envelope-message-id envelope)}]
        (try
          (let [message (provider/read-message mail envelope)]
            (swap! attempts conj (assoc attempt :read? true))
            message)
          (catch Exception failure
            (swap! attempts conj (assoc attempt :read? false))
            (throw failure)))))
    (attachment-bytes [_ envelope attachment-id]
      (provider/attachment-bytes mail envelope attachment-id))
    (page-support? [_]
      (provider/page-support? mail))))

(defn mailbox-mail!
  "Read one mailbox through email-reader, hiding the listed messages of skipped reads."
  ([mailbox search own-addresses]
   (mailbox-mail! mailbox search own-addresses #{}))
  ([{:keys [descriptor provider]} search own-addresses skipped]
   (try
     (let [attempts (atom [])
           pages (atom [])
           hidden (atom (set skipped))
           collected (mailbox/collect! (attempt-recording! provider attempts hidden pages)
                                       descriptor search)
           stopped? (true? (:stopped-at-unreadable? collected))
           stop (when stopped? (peek @attempts))
           read (cond-> @attempts stop pop)
           consumed (vec (remove @hidden skipped))]
       (cond-> {:messages (mapv #(mail/follow-up-message % own-addresses) (:messages collected))
                :errors (mapv mail/coverage-error (:gaps collected))
                :resume (:resume collected)
                :anchor-reached? (true? (:anchor-reached? collected))
                :history-exhausted? (true? (:history-exhausted? collected))
                :stopped-at-unreadable? stopped?
                :read-identities (into [] (comp (filter :read?) (map :identity)) read)
                :listed-pages @pages}
         stop (assoc :stop-identity (:identity stop))
         (seq consumed) (assoc :skipped-reads consumed)
         (:message-id stop) (assoc :stop-message-id (:message-id stop))))
    (catch Exception failure
      {:messages []
       :errors [(mail/coverage-error {:provider (:id descriptor) :gap :search-failed
                                      :error (ex-message failure)})]
       :resume nil
       :anchor-reached? false
       :history-exhausted? false}))))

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
