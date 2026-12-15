(ns unanswered-email-follow-up.logic.mail
  (:require [clojure.string :as str]))

(defn- normalized-headers
  "Keep only follow-up headers and normalize their names."
  [headers]
  (into {}
        (keep (fn [[header-name header-value]]
                (let [normalized (str/lower-case (if (keyword? header-name)
                                                   (name header-name)
                                                   (str header-name)))
                      canonical ({"listunsubscribe" "list-unsubscribe"
                                  "list-unsubscribe" "list-unsubscribe"
                                  "listid" "list-id"
                                  "list-id" "list-id"
                                  "precedence" "precedence"
                                  "autosubmitted" "auto-submitted"
                                  "auto-submitted" "auto-submitted"}
                                 normalized)]
                  (when canonical [canonical header-value]))))
        headers))

(defn- message-body
  "Choose the first nonblank HTML, text, or fallback body in that order."
  [message]
  (->> [(:html message) (:text message) (:body message)]
       (filter #(and (string? %) (not (str/blank? %))))
       first))

(defn- canonical-email
  "Normalize an address before comparing account ownership."
  [address]
  (some-> address
          str/trim
          str/lower-case))

(defn redact-private-text
  "Redact email addresses and normalize one bounded public text field."
  [value]
  (let [text (-> (str (or value ""))
                 (str/replace #"[\p{Cc}\p{Cf}]" " ")
                 (str/replace #"(?i)\b[a-z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-z0-9.-]+\.[a-z]{2,}\b"
                              "[redacted-email]")
                 (str/replace #"\s+" " ")
                 str/trim)]
    (if (> (count text) 240)
      (str (subs text 0 239) "…")
      text)))

(defn- direction
  "Classify a sender as outgoing, incoming, or unknown."
  [sender own-addresses]
  (let [sender-email (canonical-email (:email sender))
        owned (set (keep canonical-email own-addresses))]
    (cond
      (str/blank? sender-email) :unknown
      (contains? owned sender-email) :outgoing
      :else :incoming)))

(defn normalize-message
  "Shape provider mail into the follow-up detector's normalized contract."
  [provider envelope message own-addresses]
  (let [sender (or (:from message) (:from envelope))
        sender (if (sequential? sender) (first sender) sender)
        headers (:headers message)]
    {:provider (:id provider)
     :mailbox (:mailbox provider)
     :envelope-id (or (:id envelope) (:message-id envelope) (:id message))
     :message-id (or (:messageId message) (:message-id message))
     :thread-id (or (:threadId message) (:thread-id message)
                    (:threadId envelope) (:thread-id envelope))
     :references (or (:references message) (:references headers))
     :in-reply-to (or (:inReplyTo message) (:in-reply-to message)
                      (:inReplyTo headers) (:in-reply-to headers))
     :sent-at (or (:date message) (:sent-at message) (:date envelope) (:sent-at envelope))
     :direction (direction sender own-addresses)
     :from sender
     :to (or (:to message) [])
     :cc (or (:cc message) [])
     :subject (or (:subject message) (:subject envelope))
     :headers (normalized-headers headers)
     :flags (or (:flags message) (:flags envelope))
     :body (or (message-body message) "")}))
