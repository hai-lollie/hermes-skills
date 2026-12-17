(ns unanswered-email-follow-up.logic.mail
  (:require [clojure.string :as str])
  (:import [java.time Instant]))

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

(defn- header-value
  "Find a provider header by case-insensitive keyword or string name."
  [headers wanted]
  (some (fn [[header-name value]]
          (when (= wanted (str/lower-case (if (keyword? header-name)
                                            (name header-name)
                                            (str header-name))))
            value))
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

(defn redact-email-addresses
  "Replace complete email addresses before any public truncation."
  [value]
  (str/replace (str (or value ""))
               #"(?i)\b[a-z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-z0-9.-]+\.[a-z]{2,}\b"
               "[redacted-email]"))

(defn redact-private-text
  "Redact email addresses and normalize one bounded public text field."
  [value]
  (let [text (-> (str (or value ""))
                 (str/replace #"[\p{Cc}\p{Cf}]" " ")
                 (redact-email-addresses)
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

(defn- first-valid-timestamp
  "Return the first value that parses as an Instant, or nil."
  [values]
  (some (fn [value]
          (try
            (when value
              (Instant/parse value)
              value)
            (catch Exception _ nil)))
        values))

(defn rfc-message-id
  "Select the first nonblank RFC Message-ID from camelCase or snake_case keys."
  [record]
  (some #(when (and (string? %) (not (str/blank? %))) %)
        [(:messageId record) (:message-id record)]))

(defn normalize-message
  "Shape provider mail into the follow-up detector's normalized contract."
  [provider envelope message own-addresses]
  (let [sender (or (:from message) (:from envelope))
        sender (if (sequential? sender) (first sender) sender)
        headers (:headers message)]
    {:provider (:id provider)
     :mailbox (:mailbox provider)
     :envelope-id (or (:id envelope) (:message-id envelope) (:id message))
     :message-id (or (rfc-message-id message) (rfc-message-id envelope))
     :thread-id (or (:threadId message) (:thread-id message)
                    (:threadId envelope) (:thread-id envelope))
     :references (or (:references message) (header-value headers "references"))
     :in-reply-to (or (:inReplyTo message) (:in-reply-to message)
                      (header-value headers "in-reply-to"))
     :sent-at (first-valid-timestamp [(:date message) (:sent-at message)
                                      (:date envelope) (:sent-at envelope)])
     :direction (direction sender own-addresses)
     :from sender
     :to (or (:to message) [])
     :cc (or (:cc message) [])
     :subject (or (:subject message) (:subject envelope))
     :headers (normalized-headers headers)
     :flags (or (:flags message) (:flags envelope))
     :body (or (message-body message) "")}))

(defn follow-up-message
  "Project a canonical email-reader message onto the follow-up detector's contract."
  [message own-addresses]
  {:provider (:provider message)
   :mailbox (:mailbox message)
   :envelope-id (:envelope-id message)
   :message-id (:message-id message)
   :thread-id (:thread-id message)
   :references (:references message)
   :in-reply-to (:in-reply-to message)
   :sent-at (:sent-at message)
   :direction (direction (:from message) own-addresses)
   :from (:from message)
   :to (:to message)
   :cc (:cc message)
   :subject (:subject message)
   :headers (normalized-headers (:headers message))
   :flags (:flags message)
   :body (or (message-body message) "")})

(def ^:private gap-errors
  "Public wording for reader gaps that carry no provider error text."
  {:envelope-cap-reached "pagination cap reached"
   :page-cap-reached "Provider pagination page cap reached"
   :stop-anchor-missing "Incremental cursor not found within overlap"
   :resume-anchor-missing "Resume anchor not found on its page"
   :page-token-repeated "Provider pagination cursor repeated"
   :pagination-unsupported "Provider pagination unsupported"
   :envelope-unreadable "Envelope could not be listed"})

(defn coverage-error
  "Turn one email-reader gap into a sanitized coverage error of this skill."
  [{:keys [provider gap envelope-id error page-token-rejected?]}]
  (let [read-gap? (contains? #{:message-unreadable :envelope-unreadable} gap)]
    (cond-> {:provider provider
             :phase (if read-gap? :read :search)
             :gap gap
             :error (redact-private-text (or error (gap-errors gap) (name gap)))}
      read-gap? (assoc :envelope-id envelope-id)
      (true? page-token-rejected?) (assoc :page-token-rejected? true))))
