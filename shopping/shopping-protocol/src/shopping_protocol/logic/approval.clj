(ns shopping-protocol.logic.approval
  (:import [java.time Duration OffsetDateTime]
           [java.time.format DateTimeParseException]))

(def default-waiting-minutes 30)

(def order-fields
  [:item :quantity :seller :item-price :shipping :total :arrival-date :address :card-ending :invoice-name
   :installments :currency :payment-method])

(defn- moment
  "Read an ISO time with offset, refusing anything else."
  [field text]
  (try
    (.toInstant (OffsetDateTime/parse (str text)))
    (catch DateTimeParseException _
      (throw (ex-info (str "Unreadable time in " (name field)) {:reason :invalid-time :field field})))))

(defn- after?
  "True when instant a comes after instant b."
  [a b]
  (.isAfter a b))

(defn approval-status
  "Where an approval request stands: approved only by an explicit yes inside the window."
  [{:keys [asked-at answer answered-at waiting-minutes]} now]
  (let [window (Duration/ofMinutes (or waiting-minutes default-waiting-minutes))
        asked (moment :asked-at asked-at)
        now (moment :now now)
        deadline (.plus asked window)]
    (if (nil? answer)
      (if (after? now deadline)
        {:status :expired}
        {:status :waiting :minutes-left (quot (+ (.toSeconds (Duration/between now deadline)) 59) 60)})
      (let [answered (moment :answered-at answered-at)]
        (cond
          (after? answered deadline) {:status :expired}
          (not= :yes answer) {:status :not-approved :answer answer}
          (after? now (.plus answered window)) {:status :expired}
          :else {:status :approved})))))

(defn- same-value?
  "Equal values, comparing numbers by amount so 199.9 equals 199.90."
  [a b]
  (if (and (number? a) (number? b)) (== a b) (= a b)))

(defn order-changes
  "The keys whose value differs between the approved and current order, extra keys included."
  [approved current]
  (let [extra-keys (sort-by str (remove (set order-fields) (distinct (concat (keys approved) (keys current)))))]
    (filterv #(not (and (contains? approved %) (contains? current %)
                        (same-value? (get approved %) (get current %))))
             (concat order-fields extra-keys))))

(defn final-click-verdict
  "Allow the final click only for an approved, complete order whose fields are unchanged."
  [{:keys [status]} approved current]
  (let [missing (filterv #(nil? (get approved %)) order-fields)
        changed (order-changes approved current)]
    (cond
      (not= :approved status) {:click? false :reason :not-approved :status status}
      (seq missing) {:click? false :reason :incomplete-order :missing missing}
      (seq changed) {:click? false :reason :ask-again :changed changed}
      :else {:click? true})))
