(ns newsletter-unsubscribe.logic.newsletter
  (:require [clojure.string :as str]
            [newsletter-unsubscribe.logic.subscription :as subscription])
  (:import [java.time Duration Instant]
           [org.jsoup Jsoup]))

(def ^:private default-options
  {:lookback-days 28
   :frequency-window-days 7
   :minimum-messages-per-window 2
   :excluded-senders #{}
   :onboarding-window-days 14})

(defn- newsletter?
  "Return true when a message carries visible unsubscribe evidence."
  [locales {:keys [body headers]}]
  (let [visible-text (.text (Jsoup/parse (or body "")))]
    (or (contains? headers "list-unsubscribe")
        (some (fn [{:keys [unsubscribe-patterns]}]
                (some #(re-find (re-pattern %) visible-text) unsubscribe-patterns))
              locales))))

(defn sent-at
  "Read one message's sent timestamp as an instant, or nil when invalid."
  [message]
  (try
    (some-> (:sent-at message) Instant/parse)
    (catch Exception _ nil)))

(defn- inside-lookback?
  "Return true when a message falls inside the configured scan window."
  [reference-instant message lookback-days]
  (when-let [message-instant (sent-at message)]
    (and (not (.isBefore message-instant (.minus reference-instant (Duration/ofDays lookback-days))))
         (not (.isAfter message-instant reference-instant)))))

(defn- frequent-sender?
  "Return true when enough newsletters fall within the configured window."
  [messages frequency-window-days minimum-messages]
  (let [frequency-window (Duration/ofDays frequency-window-days)]
    (->> messages
         (sort-by sent-at)
         (partition minimum-messages 1)
         (some (fn [message-window]
                 (let [earlier (first message-window)
                       later (last message-window)]
                   (not (pos? (.compareTo (Duration/between (sent-at earlier) (sent-at later))
                                          frequency-window)))))))))

(defn message-key
  "Separate RFC identity from provider-local envelope identity."
  [message]
  (let [rfc-id (:message-id message)]
    (if (and (string? rfc-id) (not (str/blank? rfc-id)))
      [:rfc (str/trim rfc-id)]
      (when (:envelope-id message)
        [:envelope (:provider message) (:mailbox message) (:envelope-id message)]))))

(defn- envelope-evidence
  "What identifies a stored message besides its Message-ID; nil without an envelope ID."
  [message]
  (when (:envelope-id message)
    ((juxt :provider :mailbox :envelope-id :sent-at :subject (comp :email :from)) message)))

(defn- named-by-copies
  "A message-key that gives an unnamed message the Message-ID of its one matching copy."
  [messages]
  (let [named? #(= :rfc (first (message-key %)))
        copy-keys (->> messages
                       (filter (every-pred named? envelope-evidence))
                       (reduce #(update %1 (envelope-evidence %2) (fnil conj #{}) (message-key %2)) {}))]
    (fn [message]
      (let [[copy-key & other-keys] (when-not (named? message)
                                      (seq (copy-keys (envelope-evidence message))))]
        (if (and copy-key (nil? other-keys))
          copy-key
          (message-key message))))))

(defn- merge-copies
  "Merge duplicate evidence deterministically without dropping valid fields."
  [copies]
  (letfn [(merge-value [existing incoming]
            (cond
              (and (map? existing) (map? incoming)) (merge-with merge-value existing incoming)
              (or (nil? existing) (and (string? existing) (str/blank? existing))) incoming
              :else existing))]
    (let [ordered (sort-by pr-str copies)
          merged (reduce (fn [left right] (merge-with merge-value left right)) {} ordered)
          bodies (->> ordered (map :body) (remove str/blank?) distinct sort)
          dates (->> ordered
                     (map :sent-at)
                     (filter #(sent-at {:sent-at %}))
                     (sort-by #(sent-at {:sent-at %})))]
      (assoc merged :body (str/join "\n" bodies) :sent-at (first dates)))))

(defn- deduplicate-messages
  "Merge copies by RFC or scoped envelope identity in deterministic order."
  [messages]
  (let [identity-of (named-by-copies messages)]
    (->> messages
         (filter identity-of)
         (group-by identity-of)
         (mapv (fn [[[kind id] copies]]
                 (cond-> (merge-copies copies)
                   (= :rfc kind) (assoc :message-id id)))))))

(defn- canonical-email
  "Normalize sender identity consistently for grouping and campaign IDs."
  [message]
  (-> (get-in message [:from :email])
      (str/replace #"[\p{Cc}\p{Cf}]" " ")
      (str/replace #"\s+" " ")
      str/trim
      str/lower-case))

(defn- onboarding-start?
  "Return true when a subject begins a localized onboarding sequence."
  [locales message]
  (some (fn [{:keys [onboarding-subject-patterns]}]
          (some #(re-find (re-pattern %) (or (:subject message) "")) onboarding-subject-patterns))
        locales))

(defn- onboarding-message?
  "Return true when a message belongs to a bounded onboarding sequence."
  [locales sender-messages message onboarding-window-days]
  (let [onboarding-window (Duration/ofDays onboarding-window-days)]
    (some (fn [start]
            (when (onboarding-start? locales start)
              (let [elapsed (Duration/between (sent-at start) (sent-at message))]
                (and (not (.isNegative elapsed))
                     (not (pos? (.compareTo elapsed onboarding-window)))))))
          sender-messages)))

(defn campaigns
  "Group newsletter senders using the configured lookback and frequency window."
  ([locales messages reference-instant]
   (campaigns locales messages reference-instant {}))
  ([locales messages reference-instant options]
   (let [{:keys [lookback-days frequency-window-days minimum-messages-per-window excluded-senders
                 onboarding-window-days]}
         (merge default-options options)
         cutoff (Instant/parse reference-instant)
         excluded-senders (into #{} (map #(canonical-email {:from {:email %}})) excluded-senders)]
     (when-not (and (pos-int? lookback-days)
                    (pos-int? frequency-window-days)
                    (pos-int? minimum-messages-per-window)
                    (pos-int? onboarding-window-days))
       (throw (ex-info "Newsletter scan options must be positive integers" {:options options})))
     (->> messages
          (deduplicate-messages)
          (filter #(and (string? (get-in % [:from :email]))
                        (not (str/blank? (get-in % [:from :email])))))
          (remove #(contains? excluded-senders (canonical-email %)))
          (filter #(inside-lookback? cutoff % lookback-days))
          (filter (partial newsletter? locales))
          (group-by canonical-email)
          (keep (fn [[_ sender-messages]]
                  (let [candidate-messages
                        (remove #(onboarding-message? locales sender-messages % onboarding-window-days)
                                sender-messages)]
                    (when (frequent-sender? candidate-messages frequency-window-days minimum-messages-per-window)
                      {:sender (assoc (:from (first sender-messages))
                                      :email (canonical-email (first sender-messages)))
                       :messages (mapv (fn [message]
                                         (if-let [unsubscribe (subscription/from-message locales message)]
                                           (assoc message :unsubscribe unsubscribe)
                                           message))
                                       (sort-by sent-at candidate-messages))}))))
          (sort-by (comp :email :sender))
          vec))))
