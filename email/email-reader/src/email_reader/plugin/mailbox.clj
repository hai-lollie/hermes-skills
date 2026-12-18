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
          (and page-token (:page-token-rejected? (ex-data failure)))
          (assoc :page-token-rejected? true))))))

(defn- message-attempt
  "One envelope's canonical message, or the gap explaining why it could not be read."
  [mail descriptor envelope]
  (try
    {:message (message/canonical-message descriptor envelope (provider/read-message mail envelope))}
    (catch Exception failure
      {:gap {:gap :message-unreadable :envelope-id (:id envelope) :error (ex-message failure)}})))

(defn- read-until-unreadable
  "Read envelopes in listing order, stopping after the first one that cannot be read."
  [mail descriptor envelopes]
  (reduce (fn [attempts envelope]
            (let [attempt (message-attempt mail descriptor envelope)]
              (cond-> (conj attempts attempt)
                (:gap attempt) reduced)))
          []
          envelopes))

(defn collect!
  "Canonical messages matching the query within the limits, with coverage gaps."
  [mail descriptor {:keys [query-terms sort max-envelopes max-pages page-token after-envelope-id after-message-id
                           until-message-id stop-at-unreadable?]
                    :or {sort :newest-first}}]
  (let [limits {:max-envelopes max-envelopes
                :max-pages max-pages
                :page-token page-token
                :after-envelope-id after-envelope-id
                :after-message-id after-message-id
                :until-message-id until-message-id
                :page-support? (provider/page-support? mail)}
        walked (pagination/walk limits (page-at mail query-terms sort))
        attempts (if stop-at-unreadable?
                   (read-until-unreadable mail descriptor (:envelopes walked))
                   (mapv #(message-attempt mail descriptor %) (:envelopes walked)))
        stopped? (boolean (and stop-at-unreadable? (:gap (peek attempts))))
        account (if stopped?
                  (assoc (pagination/stop-before-unreadable walked limits (dec (count attempts)))
                         :stopped-at-unreadable? true)
                  walked)
        kept-attempts (cond->> attempts
                        stopped? (take (count (:envelopes account))))]
    (cond-> {:messages (into [] (keep :message) kept-attempts)
             :gaps (mapv #(assoc % :provider (:id descriptor))
                         (concat (:gaps account) (keep :gap attempts)))
             :resume (:resume account)
             :anchor-reached? (:anchor-reached? account)
             :history-exhausted? (:history-exhausted? account)}
      (:stopped-at-unreadable? account) (assoc :stopped-at-unreadable? true))))
