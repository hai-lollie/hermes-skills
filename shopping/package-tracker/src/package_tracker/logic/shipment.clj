(ns package-tracker.logic.shipment
  (:require [clojure.string :as str]
            [tick.core :as t]))

(def ^:private sender-brands
  {"dhl.com" "DHL"
   "fedex.com" "FedEx"
   "shipito.com" "Shipito"})

(defn- first-capture
  "Return the trimmed first regex capture, or nil when absent."
  [pattern text]
  (some-> (re-find pattern text) second str/trim))

(defn- clean-text
  "Remove invisible direction controls that interrupt mail labels."
  [message]
  (str/replace (str (:subject message) "\n" (:body message)) #"\p{Cf}" ""))

(defn- sender-brand
  "Infer a known carrier from the sender domain."
  [message]
  (when-let [sender-domain (some-> message :from :email (str/split #"@") last str/lower-case)]
    (some (fn [[domain brand]]
            (when (str/ends-with? sender-domain domain)
              brand))
          sender-brands)))

(defn- merchant
  "Choose the sender name, known brand, or subject prefix as merchant."
  [message]
  (or (get-in message [:from :name])
      (sender-brand message)
      (some-> message :subject (str/split #":") first str/trim)))

(defn- locale-patterns
  "Collect one rule category from every injected locale."
  [locales rule-key]
  (mapcat rule-key locales))

(defn- tracking-code
  "Find the first labeled tracking code containing at least one digit."
  [locales text]
  (some->> (mapcat #(re-seq (re-pattern %) text)
                   (locale-patterns locales :tracking-code-patterns))
           (map second)
           (map str/trim)
           (filter #(re-find #"\d" %))
           first
           str/upper-case))

(defn- order-id
  "Extract an order identifier using the injected locale labels."
  [locales text]
  (some #(first-capture (re-pattern %) text)
        (locale-patterns locales :order-id-patterns)))

(defn- carrier
  "Extract an explicit carrier label before sender-domain inference."
  [locales text]
  (some #(first-capture (re-pattern %) text)
        (locale-patterns locales :carrier-patterns)))

(defn- product-name
  "Extract a shipment product name from a localized subject or order summary."
  [locales text]
  (some #(first-capture (re-pattern %) text)
        (locale-patterns locales :product-name-patterns)))

(defn- without-unreached-milestones
  "Remove progress graphics and announced milestones from delivery status evidence."
  [locales text]
  (reduce (fn [remaining-text pattern]
            (str/replace remaining-text (re-pattern pattern) " "))
          text
          (mapcat #(locale-patterns locales %) [:progress-timeline-patterns :anticipated-status-patterns])))

(def ^:private progress-statuses
  #{:delayed :exception :label-created :in-transit :shipped :order-confirmed})

(defn- status-rules-by-certainty
  "Every locale's status rules, with courier events before weaker progress wording."
  [locales]
  (sort-by (comp boolean progress-statuses :status) (mapcat :status-rules locales)))

(defn- single-spaced
  "Reduce each run of spaces to one space, and each run with line breaks to one line break."
  [text]
  (-> text
      (str/replace #"[\s\p{Zs}&&[^\r\n]]+" " ")
      (str/replace #" ?[\r\n][\r\n ]*" "\n")))

(defn- delivery-status
  "Match the first delivery milestone declared with shipment context."
  [locales text]
  (let [status-text (without-unreached-milestones locales (single-spaced text))
        shipment-sentences (if (tracking-code locales status-text)
                             [status-text]
                             (filter (fn [sentence]
                                       (some #(re-find (re-pattern %) sentence)
                                             (locale-patterns locales :shipment-context-patterns)))
                                     (str/split status-text #"(?<=[.!?])\s+|[\r\n]+")))]
    (some (fn [rule]
            (when (some (fn [sentence]
                          (some #(re-find (re-pattern %) sentence) (:patterns rule)))
                        shipment-sentences)
              (:status rule)))
          (status-rules-by-certainty locales))))

(defn- message-instant
  "Convert the message sent-at value to an instant when valid."
  [message]
  (when-let [sent-at (:sent-at message)]
    (try
      (t/instant sent-at)
      (catch Exception _
        nil))))

(defn- printed-date
  "The real calendar date a text names in its locale's format, or nil."
  [date-text {:keys [date-format locale]}]
  (try
    (t/parse-date date-text (-> (t/formatter date-format (java.util.Locale/forLanguageTag locale))
                                (.withResolverStyle java.time.format.ResolverStyle/STRICT)))
    (catch Exception _
      nil)))

(def ^:private half-a-year
  "The most days between a mail and a date it prints without a year."
  183)

(defn- nearest-date
  "The date closest to the day its mail was sent, for a text without a year."
  [date-text rule sent-day]
  (let [sent-year (t/int (t/year sent-day))
        distance #(abs (t/between sent-day % :days))
        dates (->> [(dec sent-year) sent-year (inc sent-year)]
                   (keep #(printed-date (str date-text ", " %) rule))
                   (filter #(<= (distance %) half-a-year)))]
    (when (seq dates)
      (apply min-key distance dates))))

(defn- matched-date
  "The date one match of a delivery rule names, relative to the day its mail was sent."
  [[_ & [date-text :as date-parts]]
   {:keys [relative-days append-reference-year numeric-date portuguese-word-date] :as rule} sent-day]
  (cond
    relative-days (when sent-day (t/>> sent-day (t/new-period relative-days :days)))
    append-reference-year (when sent-day (nearest-date date-text rule sent-day))
    numeric-date (printed-date (str/join "/" date-parts) rule)
    portuguese-word-date (printed-date (str/join " " date-parts) rule)
    :else (printed-date date-text rule)))

(defn- estimated-delivery
  "The delivery date a mail names, counting days in the user's own timezone."
  [locales text message]
  (let [sent-at (message-instant message)]
    (some (fn [{:keys [timezone delivery-dates]}]
            (let [sent-day (some-> sent-at (t/in timezone) t/date)]
              (some (fn [rule]
                      (some-> (re-find (re-pattern (:pattern rule)) text)
                              (matched-date rule sent-day)
                              str))
                    delivery-dates)))
          locales)))

(defn order-in-message
  "The shop, order and tracking code a mail names, whether or not it holds shipping news."
  [locales message]
  (let [text (clean-text message)]
    {:merchant (merchant message)
     :order-id (order-id locales text)
     :tracking-code (tracking-code locales text)
     :source (select-keys message [:provider :message-id])}))

(defn shipment-from-message
  "Build a shipment only from evidence found with injected locale rules."
  [locales message]
  (let [text (clean-text message)
        status (delivery-status locales text)
        parcel-code (tracking-code locales text)
        delivery-date (estimated-delivery locales text message)
        carrier-name (or (carrier locales text) (sender-brand message))]
    (when (or status parcel-code)
      (assoc (select-keys message [:provider :mailbox :message-id :subject :sent-at])
             :merchant (merchant message)
             :product-name (product-name locales text)
             :order-id (order-id locales text)
             :carrier carrier-name
             :tracking-code parcel-code
             :status status
             :status-sent-at (when status (:sent-at message))
             :estimated-delivery delivery-date
             :source (select-keys message [:provider :message-id])))))
