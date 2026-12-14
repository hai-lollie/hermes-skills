(ns newsletter-unsubscribe.logic.newsletter
  (:require [clojure.string :as str]
            [newsletter-unsubscribe.logic.subscription :as subscription])
  (:import [java.time Duration Instant]
           [org.jsoup Jsoup]))

(def ^:private week (Duration/ofDays 7))
(def ^:private lookback (Duration/ofDays 28))

(defn- newsletter?
  "Return true when a message carries visible unsubscribe evidence."
  [locales {:keys [body headers]}]
  (let [visible-text (.text (Jsoup/parse (or body "")))]
    (or (contains? headers "list-unsubscribe")
        (some (fn [{:keys [unsubscribe-patterns]}]
                (some #(re-find (re-pattern %) visible-text) unsubscribe-patterns))
              locales))))

(defn- sent-at
  "Read one message's sent timestamp as an instant, or nil when invalid."
  [message]
  (try
    (some-> (:sent-at message) Instant/parse)
    (catch Exception _ nil)))

(defn- inside-lookback?
  "Return true when a message falls inside the bounded 28-day scan window."
  [reference-instant message]
  (when-let [message-instant (sent-at message)]
    (and (not (.isBefore message-instant (.minus reference-instant lookback)))
         (not (.isAfter message-instant reference-instant)))))

(defn- frequent-sender?
  "Return true when two newsletters from one sender fall within seven days."
  [messages]
  (->> messages
       (sort-by sent-at)
       (partition 2 1)
       (some (fn [[earlier later]]
               (not (pos? (.compareTo (Duration/between (sent-at earlier) (sent-at later)) week)))))))

(defn- message-key
  "Separate RFC identity from provider-local envelope identity."
  [message]
  (let [rfc-id (:message-id message)]
    (if (and (string? rfc-id) (not (str/blank? rfc-id)))
      [:rfc (str/trim rfc-id)]
      (when (:envelope-id message)
        [:envelope (:provider message) (:mailbox message) (:envelope-id message)]))))

(defn- merge-copies
  "Merge duplicate evidence deterministically without dropping valid fields."
  [copies]
  (letfn [(merge-value [existing incoming]
            (cond
              (and (map? existing) (map? incoming)) (merge-with merge-value existing incoming)
              (or (nil? existing) (and (string? existing) (str/blank? existing))) incoming
              (or (nil? incoming) (and (string? incoming) (str/blank? incoming))) existing
              :else existing))]
    (let [ordered (sort-by pr-str copies)
          merged (reduce (fn [left right] (merge-with merge-value left right)) {} ordered)
          bodies (->> ordered (map :body) (remove str/blank?) distinct sort)
          dates (->> ordered (map :sent-at) (filter #(sent-at {:sent-at %})) sort)]
      (assoc merged :body (str/join "\n" bodies) :sent-at (first dates)))))

(defn- deduplicate-messages
  "Merge copies by RFC or scoped envelope identity in deterministic order."
  [messages]
  (->> messages
       (filter message-key)
       (group-by message-key)
       vals
       (mapv merge-copies)))

(defn- canonical-email
  "Normalize sender identity consistently for grouping and campaign IDs."
  [message]
  (-> (get-in message [:from :email])
      (str/replace #"[\p{Cc}\p{Cf}]" " ")
      (str/replace #"\s+" " ")
      str/trim
      str/lower-case))

(defn campaigns
  "Group newsletter senders with more than one message inside a rolling week."
  [locales messages reference-instant]
  (let [cutoff (Instant/parse reference-instant)]
    (->> messages
         (deduplicate-messages)
         (filter #(and (string? (get-in % [:from :email]))
                       (not (str/blank? (get-in % [:from :email])))))
         (filter (partial inside-lookback? cutoff))
         (filter (partial newsletter? locales))
         (group-by canonical-email)
         (keep (fn [[_ sender-messages]]
                 (when (frequent-sender? sender-messages)
                   {:sender (assoc (:from (first sender-messages))
                                   :email (canonical-email (first sender-messages)))
                    :messages (mapv (fn [message]
                                      (if-let [unsubscribe (subscription/from-message locales message)]
                                        (assoc message :unsubscribe unsubscribe)
                                        message))
                                    (sort-by sent-at sender-messages))})))
         (sort-by (comp :email :sender))
         vec)))
