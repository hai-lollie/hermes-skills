(ns package-tracker.logic.held-code
  (:require [clojure.set :as set]
            [tick.core :as t]))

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

(defn valid-codes
  "The codes a courier accepts on a day: the words, and the digits of that very day."
  [held day]
  (into #{} (comp (filter #(= day (:valid-on % day))) (mapcat :codes)) (vals held)))

(defn- told-together
  "What the user heard about joined parcels, with the last day that told every held code."
  [tolds held]
  (let [told-on (fn [day] (into #{} (comp (filter #(= day (:delivery-day %))) (mapcat :codes)) tolds))
        delivery-day (->> (keep :delivery-day tolds)
                          (filter #(set/subset? (valid-codes held %) (told-on %)))
                          sort
                          last)]
    (cond-> {:codes (into #{} (mapcat :codes) tolds)}
      delivery-day (assoc :delivery-day delivery-day))))

(defn merged
  "The delivery codes and their sending history of entries that become one parcel."
  [entries]
  (let [held (apply merge-with latest (keep :delivery-code entries))
        tolds (keep :delivery-code-told entries)]
    (cond-> {}
      held (assoc :delivery-code held)
      (seq tolds) (assoc :delivery-code-told (told-together tolds held)))))
