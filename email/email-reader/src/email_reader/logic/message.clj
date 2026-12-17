(ns email-reader.logic.message
  (:require [clojure.string :as str])
  (:import [java.time Instant]))

(def ^:private address-headers #{"from" "to" "cc" "bcc" "reply-to" "sender" "subject" "date" "invalid"})

(defn- header-name
  "Spell a camelCase, keyword or mixed-case header name as a lower-case hyphenated string."
  [raw-name]
  (-> (if (keyword? raw-name) (name raw-name) (str raw-name))
      (str/replace #"([a-z0-9])([A-Z])" "$1-$2")
      str/lower-case))

(defn- message-headers
  "Every non-address header with a value, keyed by its canonical name."
  [headers]
  (into {}
        (keep (fn [[raw-name value]]
                (let [canonical (header-name raw-name)]
                  (when (and (some? value) (not (address-headers canonical)))
                    [canonical value]))))
        headers))

(defn- first-present
  "The first value that is not nil, a blank string or an empty collection."
  [& values]
  (some #(when-not (or (nil? %)
                       (and (string? %) (str/blank? %))
                       (and (coll? %) (empty? %)))
           %)
        values))

(defn- instant?
  "True when the value reads as an ISO-8601 instant."
  [value]
  (try
    (Instant/parse value)
    true
    (catch Exception _ false)))

(defn- single-address
  "The first address of a sender field that may be one address or a list."
  [sender]
  (if (sequential? sender) (first sender) sender))

(defn canonical-message
  "Shape one provider read and its search envelope into the provider-neutral message."
  [provider envelope message]
  (let [headers (message-headers (:headers message))
        header-address-list (fn [k] (get-in message [:headers k]))]
    {:provider (:id provider)
     :mailbox (:mailbox provider)
     :envelope-id (first-present (:id envelope) (:id message))
     :message-id (first-present (:messageId message) (:message-id message)
                                (:messageId envelope) (:message-id envelope))
     :thread-id (first-present (:threadId message) (:thread-id message)
                               (:threadId envelope) (:thread-id envelope))
     :in-reply-to (first-present (:inReplyTo message) (:in-reply-to message) (get headers "in-reply-to"))
     :references (first-present (:references message) (get headers "references"))
     :sent-at (some #(when (instant? %) %)
                    [(:date message) (:sent-at message) (:date envelope) (:sent-at envelope)])
     :from (single-address (first-present (:from message) (:from envelope)))
     :to (vec (or (first-present (:to message) (header-address-list :to)) []))
     :cc (vec (or (first-present (:cc message) (header-address-list :cc)) []))
     :subject (first-present (:subject message) (:subject envelope))
     :headers headers
     :flags (first-present (:flags message) (:flags envelope))
     :has-attachment (first-present (:hasAttachment message) (:hasAttachment envelope))
     :text (:text message)
     :html (:html message)
     :body (:body message)
     :parts (vec (or (:parts message) []))}))
