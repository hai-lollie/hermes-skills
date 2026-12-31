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

(defn mailed-codes
  "The codes a mail states for the courier, one per package."
  [locales {:keys [subject body]}]
  (let [text (plain-text (str subject "\n" body))]
    (into #{} (comp (mapcat #(re-seq % text)) (map second) (map upper-case)) (code-patterns locales))))

(defn without-codes
  "A mail without its delivery codes, so none ends up in an ordinary shipment field."
  [locales message]
  (if-let [codes (seq (mailed-codes locales message))]
    (let [alone (re-pattern (str "(?<![\\p{L}\\p{N}-])(?:" (str/join "|" codes) ")(?![\\p{L}\\p{N}-])"))
          cleared (fn [text] (-> (reduce #(str/replace %1 %2 " ") (plain-text text) (code-patterns locales))
                                 (str/replace alone " ")))]
      (-> message (update :subject cleared) (update :body cleared)))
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
  "Keep codes with one parcel: digits hold for the day they were read, words until delivery."
  [state shipment-id codes seen-at timezone]
  (update-in state [:shipments shipment-id :delivery-code] held-code/latest
             (cond-> {:codes codes :seen-at seen-at}
               (every? #(re-matches #"\d+" %) codes) (assoc :valid-on (local-day seen-at timezone)))))

(defn- without-spent-codes
  "Forget the codes of finished parcels and the codes whose day has passed."
  [state timezone now]
  (let [today (local-day now timezone)
        spent? (fn [{:keys [valid-on]}] (and valid-on (neg? (compare valid-on today))))]
    (update state :shipments
            update-vals #(cond
                           (finished? %) (dissoc % :delivery-code :delivery-code-told)
                           (spent? (:delivery-code %)) (dissoc % :delivery-code)
                           :else %))))

(defn- one-parcel
  "The one tracked parcel a mail names by its link, else by its text, never a guessed one."
  [locales state message]
  (let [[linked-order & other-orders] (linked-orders locales message)
        parcel (if linked-order
                 {:merchant (get-in message [:from :name]) :order-id linked-order}
                 (shipment/order-in-message locales message))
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

(defn- occasion
  "Why a parcel's code is to be sent now: this is its delivery day, or it was found."
  [{:keys [shipment delivery-code delivery-code-told] :as entry} timezone now]
  (let [{:keys [codes valid-on]} delivery-code
        today (local-day now timezone)
        told? (set/subset? codes (:codes delivery-code-told))]
    (cond
      (or (empty? codes) (finished? entry)) nil
      (and valid-on (not= valid-on today)) nil
      (and (= today (arriving-on shipment timezone))
           (not (and told? (= today (:delivery-day delivery-code-told))))) :delivery-day
      (not told?) :found)))

(defn- code-text
  "One message that starts with the code, so nothing can cut it off."
  [{:keys [shipment delivery-code]}]
  (let [text (str "Delivery code " (str/join " or " (sort (:codes delivery-code))) ". " (tracking/pulse-text shipment))]
    (if (> (count text) message-limit)
      (str (subs text 0 (dec message-limit)) "…")
      text)))

(defn- due-code
  "What to send about one parcel's code now, with a short code naming exactly this message."
  [[shipment-id entry] timezone now]
  (when-let [reason (occasion entry timezone now)]
    (let [text (code-text entry)
          delivery-day (when (= :delivery-day reason) (local-day now timezone))]
      {:shipment-id shipment-id
       :occasion reason
       :what text
       :code-id (format "%08x" (hash [shipment-id text delivery-day]))})))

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
        due (due-code [shipment-id entry] timezone now)
        told {:codes (get-in entry [:delivery-code :codes])}]
    (cond
      (nil? due)
      (throw (page/refusal :nothing-pending [[:shipment-id "has no delivery code to send"]]))

      (not= code-id (:code-id due))
      (throw (page/refusal :code-changed [[:code-id "must be the one printed with the message that was sent"]]))

      (= :delivery-day (:occasion due))
      (-> state
          (assoc-in [:shipments shipment-id :delivery-code-told] (assoc told :delivery-day (local-day now timezone)))
          (alert-answered shipment-id now timezone))

      :else
      (assoc-in state [:shipments shipment-id :delivery-code-told] told))))
