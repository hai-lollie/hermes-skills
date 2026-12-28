(ns package-tracker.logic.shipment
  (:require [clojure.string :as str]
            [tick.core :as t]))

(def ^:private sender-brands
  {"amiami.com" "AmiAmi"
   "dhl.com" "DHL"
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
  "Infer a known merchant or carrier from the sender domain."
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

(defn- iso-date
  "Parse one locale-formatted date and return its ISO representation."
  [date-text rule reference-instant]
  (when (or (not (:append-reference-year rule)) reference-instant)
    (let [complete-text (if (:append-reference-year rule)
                          (str date-text ", " (t/year (t/in reference-instant "UTC")))
                          date-text)
          formatter (t/formatter (:date-format rule)
                                 (java.util.Locale/forLanguageTag (:locale rule)))]
      (try
        (str (t/parse-date complete-text formatter))
        (catch Exception _
          nil)))))

(defn- relative-iso-date
  "Resolve a relative delivery phrase against the message sent instant."
  [rule reference-instant]
  (when reference-instant
    (-> reference-instant
        (t/>> (t/new-duration (:relative-days rule) :days))
        (t/in "UTC")
        t/date
        str)))

(defn- matched-date
  "Convert one regex match according to its locale date rule."
  [rule match reference-instant]
  (cond
    (:relative-days rule) (relative-iso-date rule reference-instant)
    (:numeric-date rule) (iso-date (str (second match) "/" (nth match 2) "/" (nth match 3))
                                   rule reference-instant)
    (:portuguese-word-date rule) (iso-date (str (second match) " " (nth match 2) " " (nth match 3))
                                           rule reference-instant)
    :else (iso-date (second match) rule reference-instant)))

(defn- estimated-delivery
  "Extract an absolute or sent-at-relative estimated delivery date."
  [locales text message]
  (let [reference-instant (message-instant message)]
    (some (fn [rule]
            (when-let [match (re-find (re-pattern (:pattern rule)) text)]
              (matched-date rule match reference-instant)))
          (mapcat :delivery-dates locales))))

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
