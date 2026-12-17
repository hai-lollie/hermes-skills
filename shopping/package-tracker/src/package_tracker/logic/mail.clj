(ns package-tracker.logic.mail
  (:require [clojure.string :as str]))

(def ^:private error-gaps
  "Coverage gaps that mean mail went unread, not just that a cap was reached."
  #{:search-failed :message-unreadable :envelope-unreadable :providers-not-configured})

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
   :body (or (first (remove str/blank? [(:text message) (:body message) (html-body (:html message))])) "")})

(defn sweep-outcome
  "Split reader gaps into errors (unread mail) and coverage notes (caps)."
  [gaps]
  {:errors (filterv #(error-gaps (:gap %)) gaps)
   :coverage (filterv #(not (error-gaps (:gap %))) gaps)})
