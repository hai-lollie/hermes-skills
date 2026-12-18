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
  [{:keys [provider gap envelope-id error page-token-rejected?] :as reader-gap}]
  (let [read-gap? (contains? #{:message-unreadable :envelope-unreadable} gap)]
    (cond-> {:provider provider
             :phase (if read-gap? :read :search)
             :gap gap
             :error (redact-private-text (or error (gap-errors gap) (name gap)))}
      read-gap? (assoc :envelope-id envelope-id)
      (and (= :message-unreadable gap) (:message-id reader-gap))
      (assoc :message-id (:message-id reader-gap))
      (and (= :envelope-unreadable gap) (contains? reader-gap :page-token))
      (assoc :page-token (:page-token reader-gap))
      (true? page-token-rejected?) (assoc :page-token-rejected? true))))

(defn coverage-notes
  "Split blocking coverage errors from per-provider notes counting skipped envelopes."
  [errors]
  (let [skipped? #(= :envelope-unreadable (:gap %))]
    {:errors (vec (remove skipped? errors))
     :notes (mapv (fn [[provider skipped]]
                    {:provider provider :note "Undecodable envelopes skipped" :count (count skipped)})
                  (group-by :provider (filter skipped? errors)))}))

(defn- gap-as-note
  "Errors without the given gap, which becomes a note per provider with its count."
  [errors gap note]
  (let [noted? #(= gap (:gap %))]
    {:errors (vec (remove noted? errors))
     :notes (mapv (fn [[provider noted]] {:provider provider :note note :count (count noted)})
                  (group-by :provider (filter noted? errors)))}))

(defn stopped-read-coverage
  "Turn the read failure that stopped a pass into a note; other errors stay blocking."
  [errors]
  (gap-as-note errors :message-unreadable "Read failed; the next run resumes at it"))

(defn checkpoint-gone-coverage
  "Turn an incremental checkpoint proven gone into a note; other errors stay blocking."
  [errors]
  (gap-as-note errors :stop-anchor-missing
               "Incremental checkpoint no longer found; the pass completed on the history read"))
