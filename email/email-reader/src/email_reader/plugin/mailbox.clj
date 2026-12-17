(ns email-reader.plugin.mailbox
  (:require [email-reader.logic.message :as message]
            [email-reader.logic.pagination :as pagination]
            [email-reader.plugin.provider :as provider]))

(defn- page-at
  "A page lookup for the walk that turns a failed search into a reported error."
  [mail query-terms sort]
  (fn [page-token]
    (try
      (provider/envelope-page mail query-terms page-token sort)
      (catch Exception failure
        (cond-> {:error (ex-message failure)}
          (and page-token (pagination/page-token-rejected? (:stderr (ex-data failure))))
          (assoc :page-token-rejected? true))))))

(defn- message-attempt
  "One envelope's canonical message, or the gap explaining why it could not be read."
  [mail descriptor envelope]
  (try
    {:message (message/canonical-message descriptor envelope (provider/read-message mail envelope))}
    (catch Exception failure
      {:gap {:gap :message-unreadable :envelope-id (:id envelope) :error (ex-message failure)}})))

(defn collect!
  "Canonical messages matching the query within the limits, with coverage gaps."
  [mail descriptor {:keys [query-terms sort max-envelopes max-pages page-token after-envelope-id after-message-id
                           until-message-id]
                    :or {sort :newest-first}}]
  (let [walked (pagination/walk {:max-envelopes max-envelopes
                                 :max-pages max-pages
                                 :page-token page-token
                                 :after-envelope-id after-envelope-id
                                 :after-message-id after-message-id
                                 :until-message-id until-message-id
                                 :page-support? (provider/page-support? mail)}
                                (page-at mail query-terms sort))
        attempts (mapv #(message-attempt mail descriptor %) (:envelopes walked))]
    {:messages (into [] (keep :message) attempts)
     :gaps (mapv #(assoc % :provider (:id descriptor))
                 (concat (:gaps walked) (keep :gap attempts)))
     :resume (:resume walked)
     :anchor-reached? (:anchor-reached? walked)
     :history-exhausted? (:history-exhausted? walked)}))
