(ns shopping-protocol.logic.approval
  (:require [clojure.string :as str])
  (:import [java.time Duration OffsetDateTime]
           [java.time.format DateTimeParseException]))

(def default-waiting-minutes 30)

(def order-fields
  [:item :quantity :seller :item-price :shipping :total :arrival-date :address :card-ending :invoice-name
   :installments :currency :payment-method :site])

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
  "Approval state: approved only by a yes inside the window counted from the question."
  [{:keys [asked-at answer answered-at waiting-minutes]} now]
  (let [window (Duration/ofMinutes (or waiting-minutes default-waiting-minutes))
        asked (moment :asked-at asked-at)
        now (moment :now now)
        answered (when (some? answer) (moment :answered-at answered-at))
        deadline (.plus asked window)]
    (cond
      (or (after? asked now) (and answered (or (after? asked answered) (after? answered now)))) {:status :invalid-times}
      (after? now deadline) {:status :expired}
      (nil? answer) {:status :waiting :minutes-left (quot (+ (.toSeconds (Duration/between now deadline)) 59) 60)}
      (not= :yes answer) {:status :not-approved :answer answer}
      :else {:status :approved})))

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

(defn- missing-value?
  "True for an order value that shows nothing: nil, false, blank text or a non-finite float."
  [value]
  (or (nil? value) (false? value) (and (string? value) (str/blank? value))
      (and (float? value) (not (Double/isFinite value)))))

(defn final-click-verdict
  "Allow the final click only for an approved, complete order whose fields are unchanged."
  [{:keys [status]} approved current]
  (let [missing (filterv #(missing-value? (get approved %)) order-fields)
        changed (order-changes approved current)]
    (cond
      (not= :approved status) {:click? false :reason :not-approved :status status}
      (seq missing) {:click? false :reason :incomplete-order :missing missing}
      (seq changed) {:click? false :reason :ask-again :changed changed}
      :else {:click? true})))
