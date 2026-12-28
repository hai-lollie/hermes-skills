(ns newsletter-unsubscribe.logic.mail
  (:require [clojure.string :as str]))

(def ^:private newsletter-headers
  "Canonical header names the extractor reads, including squashed spellings some providers use."
  {"list-unsubscribe" "list-unsubscribe"
   "listunsubscribe" "list-unsubscribe"
   "list-id" "list-id"
   "listid" "list-id"
   "precedence" "precedence"})

(defn- header-text
  "A header's nonblank text, joining several values with commas; nil when it has none."
  [header-value]
  (->> (if (sequential? header-value) header-value [header-value])
       (filter #(and (string? %) (not (str/blank? %))))
       (str/join ", ")
       not-empty))

(defn- list-headers
  "Keep only newsletter headers with text, joining those that share a canonical name."
  [headers]
  (->> (when (map? headers) headers)
       (keep (fn [[header-name header-value]]
               (let [canonical (newsletter-headers (str/lower-case header-name))
                     text (header-text header-value)]
                 (when (and canonical text)
                   {canonical text}))))
       (reduce (partial merge-with #(str %1 ", " %2)) {})))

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

(defn staged-message
  "Read one parsed JSON record as a message, leaving out parts of the wrong shape."
  [record]
  (let [message (into {}
                      (remove (fn [[field value]] (and (#{:subject :body} field) (not (string? value)))))
                      (when (map? record) (update-keys record keyword)))]
    (cond-> message
      (map? (:from message)) (update :from update-keys keyword)
      (contains? message :headers) (update :headers list-headers))))
