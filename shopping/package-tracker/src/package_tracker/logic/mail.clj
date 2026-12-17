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

(defn tracker-message
  "Shape one canonical email-reader message into the tracker's mail contract."
  [message]
  {:provider (:provider message)
   :mailbox (:mailbox message)
   :message-id (or (:message-id message) (:envelope-id message))
   :sent-at (:sent-at message)
   :from (:from message)
   :subject (:subject message)
   :body (or (first (remove str/blank? [(:text message) (:body message)]))
             (not-empty (html-body (:html message)))
             "")})
