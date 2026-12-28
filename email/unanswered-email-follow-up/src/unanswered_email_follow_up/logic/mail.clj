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
   :resume-anchor-unavailable "Capped page ends at a message without an ID"
   :resume-anchor-ambiguous "Capped page ends at a message whose ID repeats"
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

(def ^:private expired-skips-note
  "The note counting skip records that expired in a run; it never keeps coverage partial."
  "Skipped reads expired")

(defn expired-skip-notes
  "One note per listed mailbox counting the skip records that expired in this run."
  [expired cursor-keys]
  (into []
        (keep (fn [[provider :as cursor-key]]
                (let [count-expired (get expired cursor-key 0)]
                  (when (pos? count-expired)
                    {:provider provider :note expired-skips-note :count count-expired}))))
        cursor-keys))

(defn blocking-notes
  "Notes that keep coverage incomplete: every note but an expiry count."
  [notes]
  (filterv #(not= expired-skips-note (:note %)) notes))

(defn- present-id
  "The trimmed text of an identifier, or nil when it is absent or blank."
  [value]
  (some-> value str str/trim not-empty))

(defn- digest-hex
  "The SHA-256 of a text as lowercase hex."
  [text]
  (let [digest (.digest (java.security.MessageDigest/getInstance "SHA-256") (.getBytes ^String text "UTF-8"))]
    (apply str (map #(format "%02x" (bit-and % 0xff)) digest))))

(defn read-identity
  "Identify a listed message: its envelope ID, else its RFC Message-ID, else a digest."
  [envelope]
  (let [envelope-id (present-id (:id envelope))
        message-id (some present-id [(:messageId envelope) (:message-id envelope)])]
    (cond
      envelope-id [:envelope envelope-id]
      message-id [:message message-id]
      :else [:digest (digest-hex (pr-str (into (sorted-map) (dissoc envelope :flags))))])))

(defn counted-stop
  "The message a reading stopped at, when nothing but that read failed; else nil."
  [{:keys [stopped-at-unreadable? stop-identity errors]}]
  (when (and stopped-at-unreadable?
             (every? #(contains? #{:message-unreadable :envelope-unreadable} (:gap %)) errors))
    stop-identity))

(def ^:private position-keys
  "Search options that place a search in the listing."
  [:page-token :after-envelope-id :after-message-id])

(defn continuation-search
  "The search reading on from where a stopped reading resumes, or nil once budget is spent."
  [search {:keys [messages resume listed-pages]}]
  (let [spent-pages (max 0 (.indexOf ^java.util.List (vec listed-pages) (:page-token resume)))
        remaining (some-> (:max-envelopes search) (- (count messages) 1))]
    (when-not (and remaining (< remaining 1))
      (cond-> (merge (apply dissoc search position-keys)
                     (into {} (filter (comp some? val)) (select-keys resume position-keys)))
        remaining (assoc :max-envelopes remaining)
        (:max-pages search) (assoc :max-pages (max 1 (- (:max-pages search) spent-pages)))))))

(defn defer-skip
  "A stopped reading whose stuck read the next run skips, for want of envelope budget."
  [reading]
  (-> reading
      (dissoc :stop-identity)
      (assoc :skipped-reads (conj (vec (:skipped-reads reading)) (:stop-identity reading))
             :deferred-reads [(:stop-identity reading)])))

(defn- without-repeats
  "Gaps not repeating an earlier one, each earlier gap matching at most once."
  [earlier gaps]
  (first (reduce (fn [[kept seen] gap]
                   (if (pos? (get seen gap 0))
                     [kept (update seen gap dec)]
                     [(conj kept gap) seen]))
                 [[] (frequencies earlier)]
                 gaps)))

(defn skip-past
  "Join a reading stopped at a stuck read with the continuation that read past it."
  [reading continuation]
  (let [unlistable (filter #(= :envelope-unreadable (:gap %)) (:errors reading))]
    (merge (select-keys continuation [:resume :anchor-reached? :history-exhausted? :stopped-at-unreadable?
                                      :stop-identity :stop-message-id :listed-pages])
           {:messages (into (vec (:messages reading)) (:messages continuation))
            :errors (into (filterv #(not= :message-unreadable (:gap %)) (:errors reading))
                          (without-repeats unlistable (:errors continuation)))
            :read-identities (into (vec (:read-identities reading)) (:read-identities continuation))
            :skipped-reads (conj (vec (:skipped-reads reading)) (:stop-identity reading))})))
