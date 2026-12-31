(ns package-tracker.logic.delivery-code
  (:require [clojure.set :as set]
            [clojure.string :as str]
            [package-tracker.logic.held-code :as held-code]
            [package-tracker.logic.page :as page]
            [package-tracker.logic.shipment :as shipment]
            [package-tracker.logic.tracking :as tracking]
            [tick.core :as t])
  (:import [java.text Normalizer Normalizer$Form]
           [java.util Locale]))

(def ^:private message-limit 300)

(defn- local-day
  "The calendar day of a moment where the user lives, as yyyy-MM-dd."
  [moment timezone]
  (str (t/date (t/in (t/instant moment) timezone))))

(defn- code-patterns
  "Every wording that states a delivery code, from all locales."
  [locales]
  (map re-pattern (mapcat :delivery-code-patterns locales)))

(defn- plain-text
  "A text without invisible characters, its accented letters in one form."
  [text]
  (Normalizer/normalize (str/replace (str text) #"\p{Cf}" "") Normalizer$Form/NFC))

(defn- upper-case
  "A code in capitals, whatever the language of the machine."
  [code]
  (.toUpperCase ^String code Locale/ROOT))

(defn- whole-text
  "A mail's subject on the first line and its body after it, as one plain text."
  [{:keys [subject body]}]
  (plain-text (str (str/replace (str subject) #"\s+" " ") "\n" body)))

(defn mailed-codes
  "The codes a mail states for the courier, one per package."
  [locales message]
  (let [text (whole-text message)]
    (into #{} (comp (mapcat #(re-seq % text)) (map second) (map upper-case)) (code-patterns locales))))

(defn- code-kind
  "Digits, which end with their day, or a word, which holds until delivery."
  [code]
  (if (re-matches #"\p{N}+" code) :digits :words))

(defn- cut
  "A text without what a pattern matches, keeping the line break a match spans."
  [text pattern]
  (str/replace text pattern (fn [match]
                              (if (str/includes? (if (string? match) match (first match)) "\n") "\n" " "))))

(defn without-codes
  "A mail without its delivery codes; a word stays elsewhere, where it may be ordinary text."
  [locales message]
  (if-let [codes (seq (mailed-codes locales message))]
    (let [digits (:digits (group-by code-kind codes))
          alone (map #(re-pattern (str "(?<![\\p{L}\\p{N}-])" % "(?![\\p{L}\\p{N}-])")) digits)
          cleared (reduce cut (whole-text message) (concat (code-patterns locales) alone))
          [subject body] (str/split cleared #"\n" 2)]
      (assoc message :subject subject :body body))
    message))

(defn- linked-orders
  "The distinct orders a mail's own links name, joined like an order added from its page."
  [locales {:keys [links]}]
  (into #{}
        (comp (mapcat (fn [link] (keep #(re-find (re-pattern %) link) (mapcat :order-link-patterns locales))))
              (map #(str/join "/" (rest %))))
        links))

(defn- finished?
  "Whether a tracked parcel needs no courier any more."
  [entry]
  (contains? tracking/finished-statuses (get-in entry [:shipment :status])))

(defn- with-codes
  "Keep codes with one parcel, digits and words apart, as each kind ends at another time."
  [state shipment-id codes seen-at timezone]
  (reduce-kv (fn [kept kind kind-codes]
               (update-in kept [:shipments shipment-id :delivery-code kind] held-code/latest
                          (cond-> {:codes (set kind-codes) :seen-at seen-at}
                            (= :digits kind) (assoc :valid-on (local-day seen-at timezone)))))
             state
             (group-by code-kind codes)))

(defn- without-spent
  "One entry without the codes whose day has passed, or without any once it is finished."
  [entry today]
  (let [held (into {} (remove #(some-> (:valid-on (val %)) (compare today) neg?)) (:delivery-code entry))]
    (cond
      (finished? entry) (dissoc entry :delivery-code :delivery-code-told)
      (seq held) (assoc entry :delivery-code held)
      :else (dissoc entry :delivery-code))))

(defn- without-spent-codes
  "Forget the codes of finished parcels and the codes whose day has passed."
  [state timezone now]
  (let [today (local-day now timezone)]
    (update state :shipments update-vals #(without-spent % today))))

(defn- one-parcel
  "The one tracked parcel a mail names by its link, else by its text, never a guessed one."
  [locales state message]
  (let [[linked-order & other-orders] (linked-orders locales message)
        named (shipment/order-in-message locales message)
        parcel (if linked-order
                 (assoc (select-keys named [:merchant]) :order-id linked-order)
                 named)
        [shipment-id & others] (when (empty? other-orders) (tracking/matching-shipment-ids state parcel))]
    (when (empty? others)
      shipment-id)))

(defn- place-mailed-codes
  "Keep a mail's codes with the parcel they belong to."
  [locales timezone state message]
  (let [codes (mailed-codes locales message)
        shipment-id (when (seq codes) (one-parcel locales state message))]
    (cond-> state
      shipment-id (with-codes shipment-id codes (str (tracking/sent-at-instant message)) timezone))))

(defn record-mailed-codes
  "Keep the delivery codes of scanned mail with their parcels and forget the spent ones."
  [state locales messages timezone now]
  (-> (reduce (partial place-mailed-codes locales timezone) state messages)
      (without-spent-codes timezone now)))

(defn record-page-code
  "Keep the delivery code an official page shows; a page without one changes nothing."
  [state parcel-id {:keys [delivery-code]} timezone now]
  (cond-> state
    delivery-code (with-codes (tracking/known-shipment-id state parcel-id) #{(upper-case delivery-code)} now timezone)
    :always (without-spent-codes timezone now)))

(defn- arriving-on
  "The last day a parcel was seen out for delivery, or nil when it is not."
  [{:keys [status status-sent-at status-confirmed-at]} timezone]
  (when (= :out-for-delivery status)
    (local-day (t/max (tracking/sent-at-instant {:sent-at status-sent-at})
                      (tracking/sent-at-instant {:sent-at status-confirmed-at}))
               timezone)))

(defn- valid-codes
  "The codes a parcel's courier accepts today: its words, and digits of this very day."
  [{:keys [delivery-code]} today]
  (into #{} (comp (filter #(= today (:valid-on % today))) (mapcat :codes)) (vals delivery-code)))

(defn- occasion
  "Why a parcel's code is to be sent now: this is its delivery day, or it was found."
  [{:keys [shipment delivery-code-told] :as entry} timezone now]
  (let [today (local-day now timezone)
        codes (valid-codes entry today)
        told? (set/subset? codes (:codes delivery-code-told))]
    (cond
      (or (empty? codes) (finished? entry)) nil
      (and (= today (arriving-on shipment timezone))
           (not (and told? (= today (:delivery-day delivery-code-told))))) :delivery-day
      (not told?) :found)))

(defn- code-text
  "One message that starts with every code; only the parcel's details are ever cut."
  [codes shipment]
  (let [stated (str "Delivery code " (str/join " or " (sort codes)) ". ")
        text (str stated (tracking/pulse-text shipment))]
    (if (> (count text) message-limit)
      (str (subs text 0 (max (count stated) (dec message-limit))) "…")
      text)))

(defn- due-code
  "What to send about one parcel's code now, with a short code naming exactly this message."
  [[shipment-id entry] timezone now]
  (when-let [reason (occasion entry timezone now)]
    (let [today (local-day now timezone)
          text (code-text (valid-codes entry today) (:shipment entry))]
      {:shipment-id shipment-id
       :occasion reason
       :what text
       :code-id (format "%08x" (hash [shipment-id text (when (= :delivery-day reason) today)]))})))

(defn due-codes
  "Every delivery code the user has to hear now, with what to send and its acknowledgement."
  [state timezone now]
  (into [] (keep #(due-code % timezone now)) (sort-by key (:shipments state))))

(defn code-due?
  "Whether a parcel's delivery code is to be sent now."
  [state shipment-id timezone now]
  (some? (due-code [shipment-id (get-in state [:shipments shipment-id])] timezone now)))

(defn told-by-code
  "The parcels whose delivery day the message of a due code tells as well."
  [state timezone now]
  (into #{} (comp (filter #(= :delivery-day (:occasion %))) (map :shipment-id)) (due-codes state timezone now)))

(defn- alert-answered
  "Settle a waiting out-for-delivery alert, which the code's message told as well."
  [state shipment-id now timezone]
  (if (= :out-for-delivery (get-in state [:pending shipment-id :fingerprint :status]))
    (tracking/acknowledge-pulse state shipment-id {:id "delivery-code"} now timezone)
    state))

(defn acknowledge-code
  "Mark a delivery code as sent, only while that message is still the one due."
  [state parcel-id code-id timezone now]
  (let [shipment-id (tracking/known-shipment-id state parcel-id)
        entry (get-in state [:shipments shipment-id])
        today (local-day now timezone)
        due (due-code [shipment-id entry] timezone now)
        told {:codes (valid-codes entry today)}]
    (cond
      (nil? due)
      (throw (page/refusal :nothing-pending [[:shipment-id "has no delivery code to send"]]))

      (not= code-id (:code-id due))
      (throw (page/refusal :code-changed [[:code-id "must be the one printed with the message that was sent"]]))

      (= :delivery-day (:occasion due))
      (-> state
          (assoc-in [:shipments shipment-id :delivery-code-told] (assoc told :delivery-day today))
          (alert-answered shipment-id now timezone))

      :else
      (assoc-in state [:shipments shipment-id :delivery-code-told] told))))
