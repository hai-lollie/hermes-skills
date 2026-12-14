(ns package-tracker.logic.mail
  (:require [clojure.string :as str]))

(defn- html-body
  "Convert an HTML mail body into whitespace-normalized plain text."
  [html]
  (some-> html
          (str/replace #"(?is)<style.*?</style>" " ")
          (str/replace #"(?is)<script.*?</script>" " ")
          (str/replace #"(?s)<[^>]+>" " ")
          (str/replace "&nbsp;" " ")
          (str/replace "&amp;" "&")
          (str/replace #"\s+" " ")
          str/trim))

(defn normalize-message
  "Shape one raw provider message into the tracker's mail contract."
  [provider envelope message]
  (let [sender (or (:from message) (:from envelope))
        sent-at (or (:date message) (:sent-at message) (:date envelope) (:sent-at envelope))]
    (assoc (select-keys message [:subject :messageId])
           :provider (:id provider)
           :mailbox (:mailbox provider)
           :message-id (or (:messageId message) (:message-id message) (:id message) (:id envelope))
           :sent-at sent-at
           :from (if (sequential? sender) (first sender) sender)
           :subject (or (:subject message) (:subject envelope))
           :body (or (:text message) (:body message) (html-body (:html message)) ""))))
