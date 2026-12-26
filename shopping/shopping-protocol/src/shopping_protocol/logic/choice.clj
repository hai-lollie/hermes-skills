(ns shopping-protocol.logic.choice
  (:require [shopping-protocol.logic.letter-case :as letter-case]))

(defn card-choice
  "Pick the card: the named one only, else the only configured one, else ask the user."
  [cards card-ending]
  (cond
    (some? card-ending) (if-let [card (first (filter #(= card-ending (:ending %)) cards))]
                          {:status :chosen :card card}
                          {:status :not-configured :card-ending card-ending})
    (empty? cards) {:status :not-configured}
    (= 1 (count cards)) {:status :chosen :card (first cards)}
    :else {:status :ask-user :card-endings (mapv :ending cards)}))

(defn address-choice
  "Pick the address: the named label, else the only configured one, else ask the user."
  [addresses label]
  (cond
    (some? label) (if-let [address (first (filter #(= (letter-case/lower (str label))
                                                      (letter-case/lower (str (:label %))))
                                                  addresses))]
                    {:status :chosen :address address}
                    {:status :not-configured :address-label label})
    (empty? addresses) {:status :not-configured}
    (= 1 (count addresses)) {:status :chosen :address (first addresses)}
    :else {:status :ask-user :address-labels (mapv :label addresses)}))

(defn sign-in-route
  "The first configured password system that is available here; otherwise the user decides."
  [password-systems available]
  (if-let [system (first (filter available password-systems))]
    {:status :chosen :password-system system}
    {:status :ask-user :configured (vec password-systems)}))
