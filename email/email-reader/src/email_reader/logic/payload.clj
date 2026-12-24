(ns email-reader.logic.payload
  (:require [clojure.string :as str]
            [email-reader.logic.message :as message]))

(defn- rfc-message-id
  "The RFC Message-ID of a provider record, from camelCase or kebab-case keys."
  [record]
  (some #(when (and (string? %) (not (str/blank? %))) %)
        [(:messageId record) (:message-id record)]))

(defn listing
  "The envelopes, next page token and unlistable envelopes of one search payload."
  [payload]
  (cond
    (vector? payload) {:envelopes payload :next-page nil :gaps []}
    (and (map? payload) (vector? (:envelopes payload)))
    {:envelopes (:envelopes payload)
     :next-page (some-> (:nextPage payload) str str/trim not-empty)
     :gaps (mapv (fn [error] {:gap :envelope-unreadable :envelope-id (:id error)})
                 (:errors payload))}
    :else (throw (ex-info "Invalid mail search payload" {:payload-type (type payload)}))))

(defn- same-or-unknown?
  "True when either identity is missing or both are equal."
  [left right]
  (or (nil? left) (nil? right) (= left right)))

(defn message-for-envelope
  "The envelope's own message with a sender and string bodies, or a refusal."
  [payload envelope]
  (let [sender (message/first-present (:from payload) (:from envelope))
        sender-email (:email (if (sequential? sender) (first sender) sender))]
    (when-not (and (map? payload)
                   (nil? (:error payload))
                   (same-or-unknown? (some-> (:id payload) str) (some-> (:id envelope) str))
                   (same-or-unknown? (rfc-message-id payload) (rfc-message-id envelope))
                   (string? sender-email)
                   (not (str/blank? sender-email))
                   (every? #(or (nil? %) (string? %)) ((juxt :text :html :body) payload)))
      (throw (ex-info "Invalid mail message payload" {:payload-type (type payload)})))
    payload))

(defn identified?
  "True when both the read message and its envelope name an RFC Message-ID."
  [payload envelope]
  (boolean (and (rfc-message-id payload) (rfc-message-id envelope))))
