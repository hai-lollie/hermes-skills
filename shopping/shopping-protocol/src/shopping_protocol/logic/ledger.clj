(ns shopping-protocol.logic.ledger
  (:require [clojure.string :as str]
            [shopping-protocol.logic.money :as money])
  (:import [java.time OffsetDateTime YearMonth ZoneId]
           [java.time.format DateTimeFormatter DateTimeParseException]))

(defn- refuse-entry
  "Throw for a purchase field the ledger cannot keep."
  [field]
  (throw (ex-info (str "Unusable purchase field: " (name field)) {:reason :invalid-purchase :field field})))

(defn- offset-time
  "Read an ISO time with offset, refusing anything else."
  [field text]
  (try
    (OffsetDateTime/parse (str text))
    (catch DateTimeParseException _ (refuse-entry field))))

(defn- refuse-unless-cents
  "Throw unless the amount is positive and exact to the cent."
  [amount]
  (when-not (money/whole-cents? amount)
    (throw (ex-info "The purchase amount is not a positive amount in whole cents"
                    {:reason :invalid-amount :field :amount}))))

(defn- local-month
  "The year and month of a time, seen in the given zone."
  [text zone]
  (YearMonth/from (.atZoneSameInstant (offset-time :at text) (ZoneId/of zone))))

(defn- reservation?
  "True for a ledger line that holds budget for an order not placed yet."
  [line]
  (= :reservation (:kind line)))

(defn- live-reservation?
  "True for a reservation made no longer ago than the reservation hours."
  [now hours {:keys [at] :as line}]
  (and (reservation? line)
       (not (.isBefore (offset-time :at at) (.minusHours (offset-time :at now) hours)))))

(defn- card-lines
  "The ledger lines of one card in one currency."
  [entries card-ending currency]
  (filter #(and (= card-ending (:card-ending %)) (= currency (:currency %))) entries))

(defn month-spent
  "What this card's purchases spent in this currency in the local month that contains now."
  [entries card-ending currency now zone]
  (let [month (local-month now zone)]
    (->> (card-lines entries card-ending currency)
         (remove reservation?)
         (filter #(= month (local-month (:at %) zone)))
         (map :amount)
         (reduce + 0M)
         money/cents)))

(defn- reserved
  "What this card's live reservations hold in this currency, made in any month."
  [entries card-ending currency now hours]
  (->> (card-lines entries card-ending currency)
       (filter #(live-reservation? now hours %))
       (map :amount)
       (reduce + 0M)
       money/cents))

(defn- stale-reservations
  "Purchase ids of this card's reservations in this currency that are too old to count."
  [entries card-ending currency now hours]
  (->> (card-lines entries card-ending currency)
       (filter reservation?)
       (remove #(live-reservation? now hours %))
       (mapv :purchase-id)))

(defn monthly-cap-verdict
  "Check a purchase against the card's cap, this month's purchases and live reservations."
  [{:keys [ending max-spend-month max-spend-currency]} entries {:keys [amount] :as purchase} now zone hours]
  (refuse-unless-cents amount)
  (let [currency (money/checked-currency :currency (:currency purchase))
        spent (month-spent entries ending currency now zone)
        held (reserved entries ending currency now hours)]
    (assoc (cond
             (nil? max-spend-month) {:verdict :no-cap}
             (not= max-spend-currency currency) {:verdict :currency-mismatch :cap-currency max-spend-currency
                                                 :purchase-currency currency}
             :else (let [cap (money/cents max-spend-month)
                         remaining (money/cents (- max-spend-month spent held amount))]
                     (if (neg? remaining)
                       {:verdict :over-cap :cap cap :over-by (money/cents (- remaining))}
                       {:verdict :within-cap :cap cap :remaining-after remaining})))
           :spent spent
           :reserved held
           :stale-reservations (stale-reservations entries ending currency now hours))))

(def ^:private max-purchase-id 128)

(def ^:private kinds #{:purchase :reservation})

(def ^:private details [:card-ending :amount :currency :site])

(defn- refuse-unless-purchase-id
  "Throw unless the purchase id is non-blank text of at most 128 characters."
  [purchase-id]
  (when-not (and (string? purchase-id) (not (str/blank? purchase-id)) (<= (count purchase-id) max-purchase-id))
    (throw (ex-info "The purchase id is not usable" {:reason :invalid-purchase-id :field :purchase-id}))))

(defn- line-fields
  "Check a ledger line's time, card, amount, currency and site, keeping only those."
  [{:keys [at card-ending amount currency site]}]
  (offset-time :at at)
  (when-not (and (string? card-ending) (re-matches #"\d{4}" card-ending)) (refuse-entry :card-ending))
  (refuse-unless-cents amount)
  (when-not (money/currency-code? currency) (refuse-entry :currency))
  (when-not (and (string? site) (not (str/blank? site))) (refuse-entry :site))
  {:at at :card-ending card-ending :amount (money/cents amount) :currency currency :site site})

(defn entry
  "Check one stored ledger line; one without kind and purchase id is an older purchase."
  [{:keys [kind purchase-id] :as line}]
  (cond
    (not (or (contains? line :kind) (contains? line :purchase-id))) (line-fields line)
    (kinds kind) (do (refuse-unless-purchase-id purchase-id)
                     (assoc (line-fields line) :kind kind :purchase-id purchase-id))
    :else (refuse-entry :kind)))

(defn stored-entries
  "Check every stored ledger line, refusing the ledger whole when two share a purchase id."
  [lines]
  (let [checked (mapv entry lines)
        purchase-ids (keep :purchase-id checked)]
    (when-not (= (count purchase-ids) (count (set purchase-ids)))
      (throw (ex-info "Two ledger lines share a purchase id" {:reason :duplicate-purchase-id})))
    checked))

(defn- requested-line
  "A new ledger line of a kind from a request, its currency trimmed and in capitals."
  [request kind]
  (entry (assoc request :kind kind :currency (money/checked-currency :currency (:currency request)))))

(defn purchase-entry
  "The ledger line for a placed order: kind, purchase id, time, card, amount and site only."
  [request]
  (requested-line request :purchase))

(defn- same-details?
  "True when two ledger lines name the same card, amount, currency and site."
  [line other]
  (= (select-keys line details) (select-keys other details)))

(defn- line-for
  "The ledger line recorded under a purchase id, or nil."
  [entries purchase-id]
  (first (filter #(= purchase-id (:purchase-id %)) entries)))

(defn- without
  "The ledger lines other than the one recorded under a purchase id."
  [entries purchase-id]
  (filterv #(not= purchase-id (:purchase-id %)) entries))

(defn- appended
  "A ledger change that adds the line after the given entries and reports the outcome."
  [entries line outcome]
  (let [updated (conj entries line)]
    {:outcome (assoc outcome :entries (count updated)) :entries updated}))

(defn record-purchase
  "Record a placed order once, replacing its reservation; other details on its id conflict."
  [entries request]
  (let [{:keys [purchase-id] :as line} (purchase-entry request)
        earlier (line-for entries purchase-id)]
    (cond
      (nil? earlier) (appended entries line {:recorded? true})
      (not (same-details? earlier line)) {:outcome {:error :purchase-id-conflict}}
      (reservation? earlier) (appended (without entries purchase-id) line {:recorded? true})
      :else {:outcome {:recorded? true :already-recorded? true}})))

(defn- expires-at
  "When a reservation made at a time stops counting, as ISO text with that time's offset."
  [at hours]
  (.format (.plusHours (offset-time :at at) hours) DateTimeFormatter/ISO_OFFSET_DATE_TIME))

(defn reserve
  "Hold an order's amount while it fits the cap; a retry renews its hold to now."
  [card entries request zone hours]
  (let [{:keys [purchase-id at] :as line} (requested-line (assoc request :card-ending (:ending card)) :reservation)
        earlier (line-for entries purchase-id)
        live? (live-reservation? at hours earlier)
        verdict (monthly-cap-verdict card (without entries purchase-id) line at zone hours)]
    (cond
      (not (or (nil? earlier) (and (reservation? earlier) (same-details? earlier line))))
      {:outcome {:error :purchase-id-conflict}}
      (#{:within-cap :no-cap} (:verdict verdict))
      {:outcome (cond-> (assoc verdict :verdict :reserved :purchase-id purchase-id :expires-at (expires-at at hours))
                  live? (assoc :already-reserved? true)
                  (and earlier (not live?)) (assoc :renewed? true))
       :entries (conj (without entries purchase-id) line)}
      :else
      {:outcome (cond-> verdict
                  earlier (assoc :expires-at (expires-at (:at earlier) hours))
                  live? (assoc :reservation-kept? true))})))

(defn release
  "Drop an unused reservation; a recorded purchase or an unknown purchase id stays as it is."
  [entries purchase-id]
  (refuse-unless-purchase-id purchase-id)
  (case (:kind (line-for entries purchase-id))
    :reservation {:outcome {:released? true :purchase-id purchase-id} :entries (without entries purchase-id)}
    :purchase {:outcome {:released? false :reason :already-recorded}}
    {:outcome {:released? false :reason :not-reserved}}))
