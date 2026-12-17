(ns email-reader.plugin.mailbox
  (:require [email-reader.logic.message :as message]
            [email-reader.logic.pagination :as pagination]
            [email-reader.plugin.provider :as provider]))

(defn- page-at
  "A page lookup for the walk that turns a failed search into a reported error."
  [mail query-terms]
  (fn [page-token]
    (try
      (provider/envelope-page mail query-terms page-token)
      (catch Exception failure
        {:error (ex-message failure)}))))

(defn- message-attempt
  "One envelope's canonical message, or the gap explaining why it could not be read."
  [mail descriptor envelope]
  (try
    {:message (message/canonical-message descriptor envelope (provider/read-message mail envelope))}
    (catch Exception failure
      {:gap {:gap :message-unreadable :envelope-id (:id envelope) :error (ex-message failure)}})))

(defn collect!
  "Read every message matching the query within the limits, as canonical messages with coverage gaps.
  Options: :query-terms, :max-envelopes, :max-pages, and the :page and :after-envelope-id of a
  previous :resume to continue a capped collection."
  [mail descriptor {:keys [query-terms max-envelopes max-pages page after-envelope-id]}]
  (let [walked (pagination/walk {:max-envelopes max-envelopes
                                 :max-pages max-pages
                                 :page page
                                 :after-envelope-id after-envelope-id
                                 :page-support? (provider/page-support? mail)}
                                (page-at mail query-terms))
        attempts (mapv #(message-attempt mail descriptor %) (:envelopes walked))]
    {:messages (into [] (keep :message) attempts)
     :gaps (mapv #(assoc % :provider (:id descriptor))
                 (concat (:gaps walked) (keep :gap attempts)))
     :resume (:resume walked)
     :history-exhausted? (:history-exhausted? walked)}))
