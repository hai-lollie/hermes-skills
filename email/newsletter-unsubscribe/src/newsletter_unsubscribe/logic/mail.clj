(ns newsletter-unsubscribe.logic.mail
  (:require [clojure.string :as str]))

(def ^:private newsletter-headers
  "Canonical header names the extractor reads, including squashed spellings some providers use."
  {"list-unsubscribe" "list-unsubscribe"
   "listunsubscribe" "list-unsubscribe"
   "list-id" "list-id"
   "listid" "list-id"
   "precedence" "precedence"})

(defn- list-headers
  "Keep only newsletter headers with a value, under their canonical names."
  [headers]
  (into {}
        (keep (fn [[header-name header-value]]
                (let [canonical (newsletter-headers header-name)]
                  (when (and canonical (some? header-value))
                    [canonical header-value]))))
        headers))

(defn- message-body
  "Choose the first nonblank HTML, text, or fallback body in that order."
  [message]
  (->> [(:html message) (:text message) (:body message)]
       (filter #(and (string? %) (not (str/blank? %))))
       first))

(defn newsletter-message
  "Shape one canonical message into the newsletter extractor's privacy boundary."
  [message]
  {:provider (:provider message)
   :mailbox (:mailbox message)
   :envelope-id (:envelope-id message)
   :message-id (:message-id message)
   :sent-at (:sent-at message)
   :from (:from message)
   :subject (:subject message)
   :headers (list-headers (:headers message))
   :body (or (message-body message) "")})
