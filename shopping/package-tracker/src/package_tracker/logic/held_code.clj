(ns package-tracker.logic.held-code
  (:require [tick.core :as t]))

(defn latest
  "The codes that hold after another reading; those of one day or moment hold together."
  [known found]
  (if (and known found)
    (let [age (compare (t/instant (:seen-at found)) (t/instant (:seen-at known)))
          newest (if (neg? age) known found)]
      (if (or (zero? age)
              (and (:valid-on known) (= (:valid-on known) (:valid-on found))))
        (assoc newest :codes (into (:codes known) (:codes found)))
        newest))
    (or known found)))

(defn- told-together
  "What the user heard about joined parcels, with a delivery day only when all share it."
  [tolds]
  (let [[delivery-day & other-days] (distinct (map :delivery-day tolds))]
    (cond-> {:codes (into #{} (mapcat :codes) tolds)}
      (and delivery-day (empty? other-days)) (assoc :delivery-day delivery-day))))

(defn merged
  "The delivery codes and their sending history of entries that become one parcel."
  [entries]
  (let [held (apply merge-with latest (keep :delivery-code entries))
        tolds (keep :delivery-code-told entries)]
    (cond-> {}
      held (assoc :delivery-code held)
      (seq tolds) (assoc :delivery-code-told (told-together tolds)))))
