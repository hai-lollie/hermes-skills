(ns newsletter-unsubscribe.logic.mail
  (:require [clojure.string :as str]))

(defn- normalized-headers
  "Keep only newsletter headers and normalize their names."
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
                                  "precedence" "precedence"}
                                 normalized)]
                  (when canonical [canonical header-value]))))
        headers))

(defn- message-body
  "Choose the first nonblank HTML, text, or fallback body in that order."
  [message]
  (->> [(:html message) (:text message) (:body message)]
       (filter #(and (string? %) (not (str/blank? %))))
       first))

(defn normalize-message
  "Shape provider mail into the newsletter extractor's privacy boundary."
  [provider envelope message]
  (let [sender (or (:from message) (:from envelope))]
    {:provider (:id provider)
     :mailbox (:mailbox provider)
     :envelope-id (or (:id envelope) (:message-id envelope))
     :message-id (or (:messageId message) (:message-id message))
     :sent-at (or (:date message) (:sent-at message) (:date envelope) (:sent-at envelope))
     :from (if (sequential? sender) (first sender) sender)
     :subject (or (:subject message) (:subject envelope))
     :headers (normalized-headers (:headers message))
     :body (or (message-body message) "")}))
