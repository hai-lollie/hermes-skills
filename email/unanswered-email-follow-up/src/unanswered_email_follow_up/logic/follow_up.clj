(ns unanswered-email-follow-up.logic.follow-up
  (:require [clojure.string :as str]
            [unanswered-email-follow-up.logic.mail :as mail])
  (:import [java.time Duration Instant]
           [org.jsoup Jsoup]))

(def ^:private default-options
  {:unanswered-after-days 7})

(defn- sent-at
  "Read a message timestamp as an instant, or nil when invalid."
  [message]
  (try
    (some-> (:sent-at message) Instant/parse)
    (catch Exception _ nil)))

(defn- older-than-cutoff?
  "Return true only for valid timestamps strictly older than the cutoff."
  [reference-instant message unanswered-after-days]
  (when-let [message-instant (sent-at message)]
    (and (.isBefore message-instant
                    (.minus reference-instant (Duration/ofDays unanswered-after-days)))
         (not (.isAfter message-instant reference-instant)))))

(defn- latest-content-document
  "Parse a message and remove quoted or non-content HTML blocks."
  [body]
  (let [document (Jsoup/parse (or body ""))]
    (.. document (select "script, style, blockquote") (remove))
    document))

(defn- searchable-text
  "Return latest visible text without URL query strings."
  [body]
  (-> (.text (latest-content-document body))
      (str/replace #"(?iu)https?://\S+" "")))

(defn- explicit-request?
  "Return true when latest content contains an explicit request phrase."
  [locales body]
  (let [visible-text (searchable-text body)]
    (some (fn [{:keys [direct-request-patterns]}]
            (some #(re-find (re-pattern %) visible-text) direct-request-patterns))
          locales)))

(defn- direct-request?
  "Return true when visible text contains a direct request or question."
  [locales body]
  (or (explicit-request? locales body)
      (let [visible-text (searchable-text body)]
        (some (fn [{:keys [question-patterns]}]
                (some #(re-find (re-pattern %) visible-text) question-patterns))
              locales))))

(defn- automated?
  "Exclude automated senders, newsletters, and transactional messages."
  [locales {:keys [from body headers subject]}]
  (let [sender (get-in from [:email])
        visible-text (searchable-text body)
        auto-submitted (some-> (get headers "auto-submitted") str str/trim str/lower-case)]
    (or (some-> (get headers "list-unsubscribe") str str/trim not-empty)
        (and auto-submitted (not= "no" auto-submitted))
        (some (fn [{:keys [automated-sender-patterns automated-content-patterns
                           transactional-subject-patterns]}]
                (or (and (string? sender)
                         (some #(re-find (re-pattern %) sender) automated-sender-patterns))
                    (some #(re-find (re-pattern %) visible-text) automated-content-patterns)
                    (and (string? subject)
                         (some #(re-find (re-pattern %) subject) transactional-subject-patterns))))
              locales))))

(defn- canonical-email
  "Normalize one participant address for thread matching."
  [address]
  (-> (str (or address ""))
      (str/replace #"[\p{Cc}\p{Cf}]" " ")
      (str/replace #"\s+" " ")
      str/trim
      str/lower-case))

(defn- participants
  "Collect sorted canonical sender and recipient addresses."
  [{:keys [from to cc]}]
  (let [addresses (concat [(:email from)] (map :email to) (map :email cc))]
    (->> addresses
         (filter #(and (string? %) (not (str/blank? %))))
         (map canonical-email)
         distinct
         sort
         vec)))

(defn- normalized-subject
  "Remove reply and forward prefixes from a thread subject."
  [subject]
  (-> (str (or subject ""))
      (str/replace #"(?i)^\s*(?:(?:re|res|fwd|fw|enc):\s*)+" "")
      (str/replace #"\s+" " ")
      str/trim
      str/lower-case))

(defn- greeting-line?
  "Return true for a greeting-only line without a substantive request."
  [line]
  (boolean
   (or (re-find #"(?iu)^\s*(?:(?:olá|oi|hello|hi|dear|bom dia|boa tarde|boa noite)\s*[,!-]?\s*(?:[\p{L}\p{M}]+)?\s*[.!?]?|tudo bem\??|how are you\??|espero que (?:você )?esteja bem|espero que vocês estejam bem|i hope you are well|i hope this email finds you well)\s*[.!?]?\s*$"
                (str line))
       (re-find #"(?iu)^\s*como (?:você está|vocês estão)\s*[.!?]?\s*$" (str line)))))

(defn- block-separated-text
  "Insert line boundaries around visible blocks before extracting whole text."
  [document]
  (doseq [element (.select document "p, li, div")]
    (.before element "\n")
    (.after element "\n"))
  (.wholeText document))

(defn- visible-summary
  "Select a direct request or the first visible sentence, up to 240 chars."
  [locales body]
  (let [document (latest-content-document body)
        raw-lines (str/split-lines (block-separated-text document))
        lines (->> raw-lines
                   (map mail/redact-email-addresses)
                   (map #(str/replace % #"(?iu)https?://\S+?([.!?])(?=\s|$)|https?://\S+" "$1"))
                   (remove #(str/starts-with? (str/trim %) ">"))
                   (remove #(and (greeting-line? %) (not (explicit-request? locales %)))))
        sentences (->> lines
                       (mapcat #(re-seq #"[^.!?]+[.!?]?" %))
                       (map #(-> % (str/replace #"\s+" " ") str/trim))
                       (remove str/blank?))
        summary (or (some #(when (and (explicit-request? locales %) (not (greeting-line? %))) %) sentences)
                    (some #(when (and (direct-request? locales %) (not (greeting-line? %))) %) sentences)
                    (first sentences)
                    "")]
    (if (> (count summary) 240)
      (str (subs summary 0 239) "…")
      summary)))

(defn- conversation-fallback
  "Build a scoped subject/participant fallback for standalone messages."
  [{:keys [provider mailbox subject] :as message}]
  (if (or provider mailbox)
    [:conversation provider mailbox (normalized-subject subject) (participants message)]
    [:subject (normalized-subject subject) (participants message)]))

(defn- rfc-identities
  "Return individual RFC message IDs from arrays or scalar header values."
  [value]
  (cond
    (nil? value) []
    (sequential? value) (vec (mapcat rfc-identities value))
    (string? value) (let [bracketed (seq (re-seq #"<[^<>]+>" value))]
                      (if bracketed
                        (vec bracketed)
                        (vec (remove str/blank? (str/split value #"\s+")))))
    :else []))

(defn- thread-identity
  "Identify a scoped native thread, RFC reference, or conversation fallback."
  [{:keys [thread-id references in-reply-to message-id provider mailbox] :as message}]
  (let [reference (first (rfc-identities references))
        reply-reference (first (rfc-identities in-reply-to))]
    (or (when thread-id
          (if (or provider mailbox)
            [:native provider mailbox thread-id]
            thread-id))
        reference
        reply-reference
        (when (and (string? message-id) (not (str/blank? message-id))) message-id)
        (conversation-fallback message))))

(defn- message-links
  "Collect every native, RFC, and eligible fallback conversation identity."
  [{:keys [thread-id message-id references in-reply-to provider mailbox] :as message}]
  (let [native (when thread-id [:native provider mailbox thread-id])
        linked-references (mapcat rfc-identities [references in-reply-to])
        own-identity (when (and (string? message-id) (not (str/blank? message-id))) [message-id])]
    (vec (concat (when native [native])
                 (map #(vector :rfc %) (concat own-identity linked-references))
                 (when (and (nil? native) (empty? linked-references))
                   [(conversation-fallback message)])))))

(defn- find-root
  "Resolve one union-find identity to its current thread root."
  [parents identity]
  (let [parent (get parents identity identity)]
    (if (= parent identity)
      identity
      (find-root parents parent))))

(defn- union-links
  "Join every identity belonging to one message into one component."
  [parents links]
  (let [thread-root (find-root parents (first links))]
    (reduce (fn [updated-parents identity]
              (let [identity-root (find-root updated-parents identity)]
                (if (= thread-root identity-root)
                  updated-parents
                  (assoc updated-parents identity-root thread-root))))
            parents
            links)))

(defn- thread-groups
  "Group messages by their transitively connected conversation identities."
  [messages]
  (let [parents (reduce (fn [links message]
                          (union-links links (message-links message)))
                        {}
                        messages)]
    (group-by (fn [message]
                (find-root parents (first (message-links message))))
              messages)))

(defn- bounded-context
  "Keep at most 2000 trailing characters for a tailored reply draft."
  [body]
  (let [context (-> (.text (latest-content-document body))
                    (str/replace #"\s+" " ")
                    str/trim)]
    (subs context (max 0 (- (count context) 2000)))))

(defn- message-evidence
  "A read message's identity: RFC Message-ID, else its envelope, time and thread; or nil."
  [{:keys [message-id provider mailbox envelope-id sent-at] :as message}]
  (let [present (fn [value] (when (and (string? value) (not (str/blank? value))) value))]
    (cond
      (present message-id) [:rfc message-id]
      (and (present envelope-id) (present sent-at))
      [:envelope provider mailbox envelope-id sent-at (thread-identity message)]
      :else nil)))

(defn- candidate
  "Shape one thread's latest incoming request as a follow-up candidate."
  [locale-rules message]
  (let [{:keys [locale reply-suggestion]} locale-rules]
    {:thread-id (thread-identity message)
     :subject (:subject message)
     :summary (visible-summary [locale-rules] (:body message))
     :reply-context (bounded-context (:body message))
     :language locale
     :reply-suggestion reply-suggestion
     :latest-evidence (message-evidence message)
     :latest-sent-at (:sent-at message)
     :latest-message message}))

(defn- best-locale
  "Choose the locale with the strongest visible language evidence."
  [locales body]
  (let [visible-text (searchable-text body)
        score (fn [locale-rules]
                (reduce +
                        (map (fn [pattern]
                               (count (re-seq (re-pattern pattern) visible-text)))
                             (:language-patterns locale-rules))))]
    (->> locales
         (map #(assoc % :language-score (score %)))
         (sort-by :language-score >)
         first)))

(defn- own-ids
  "The RFC Message-IDs by which reply headers may name a message; usually one."
  [message]
  (set (rfc-identities (:message-id message))))

(defn- answered-ids
  "The Message-IDs a message's reply headers name."
  [message]
  (mapcat #(rfc-identities (% message)) [:references :in-reply-to]))

(defn- ids-before
  "The Message-IDs that mail sent up to an instant answers, directly or through others."
  [instant messages]
  (let [answered-by-id (reduce (fn [answered [id message]] (update answered id (fnil into []) (answered-ids message)))
                               {}
                               (for [message messages, id (own-ids message)] [id message]))
        no-later? #(some-> (sent-at %) (.isAfter instant) not)]
    (loop [pending (into [] (comp (filter no-later?) (mapcat answered-ids)) messages)
           earlier #{}]
      (if-let [id (peek pending)]
        (recur (cond-> (pop pending)
                 (not (earlier id)) (into (answered-by-id id)))
               (conj earlier id))
        earlier))))

(defn- possibly-answered?
  "True when an own message of unknown or equal time may have come after the request."
  [request messages]
  (let [request-instant (sent-at request)
        dated (into #{} (comp (filter sent-at) (keep (comp not-empty own-ids))) messages)
        copy? (fn [ids message]
                (and (= :outgoing (:direction message)) (some ids (own-ids message))))
        older? (fn [ids]
                 (some (ids-before request-instant (remove #(copy? ids %) messages)) ids))]
    (boolean
     (some (fn [message]
             (and (= :outgoing (:direction message))
                  (if-let [message-instant (sent-at message)]
                    (= message-instant request-instant)
                    (not (dated (own-ids message))))
                  (not (older? (own-ids message)))))
           messages))))

(defn candidates
  "Find threads whose latest decisive message is an unanswered request, oldest first."
  ([locales messages reference-instant]
   (candidates locales messages reference-instant {}))
  ([locales messages reference-instant options]
   (let [unanswered-after-days (or (:unanswered-after-days options) (:unanswered-after-days default-options))
         cutoff (Instant/parse reference-instant)]
     (when-not (pos-int? unanswered-after-days)
       (throw (ex-info "Unanswered cutoff must be a positive integer" {:options options})))
     (->> messages
          (thread-groups)
          (keep (fn [[_ thread-messages]]
                  (let [decisive-messages (remove #(and (= :incoming (:direction %))
                                                        (automated? locales %))
                                                  thread-messages)
                        latest (last (sort-by (juxt sent-at #(= :incoming (:direction %))) decisive-messages))]
                    (when (and (= :incoming (:direction latest))
                               (older-than-cutoff? cutoff latest unanswered-after-days)
                               (not (possibly-answered? latest thread-messages))
                               (or (direct-request? locales (:body latest))
                                   (some #(= :outgoing (:direction %)) thread-messages)))
                      latest))))
          (sort-by sent-at)
          (mapv #(candidate (best-locale locales (:body %)) %))))))

(defn read-evidence
  "The evidence of every read message, to test whether a candidate's latest was read."
  [messages]
  (into #{} (keep message-evidence) messages))
