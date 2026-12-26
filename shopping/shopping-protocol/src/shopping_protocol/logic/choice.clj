(ns shopping-protocol.logic.choice
  (:require [clojure.string :as str])
  (:import [java.text Normalizer Normalizer$Form]))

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

(defn- plain-text
  "Lower-case text without accents, with digit groups such as postcodes joined."
  [text]
  (-> (Normalizer/normalize (str text) Normalizer$Form/NFD)
      (str/replace #"\p{M}" "")
      str/lower-case
      (str/replace #"(\d)[-.](\d)" "$1$2")))

(defn- address-tokens
  "The words, single letters and numbers of an address, in order."
  [text]
  (re-seq #"[a-z]+|\d+" (plain-text text)))

(defn- digits?
  "True when an address token is a number."
  [token]
  (boolean (re-matches #"\d+" token)))

(defn- labelled-numbers
  "Each house, flat or block number of up to four digits with the token just before it."
  [tokens]
  (filter (fn [[_ number]] (and (digits? number) (<= (count number) 4))) (map vector tokens (rest tokens))))

(defn same-address?
  "True when the shown address has every configured token and label, and no other number."
  [{:keys [matches]} shown]
  (let [wanted (address-tokens matches)
        known (set wanted)
        seen (address-tokens shown)
        seen-known (filter known seen)]
    (boolean (and (some digits? wanted)
                  (every? (set seen) wanted)
                  (every? known (filter digits? seen))
                  (every? (set (labelled-numbers seen-known)) (labelled-numbers wanted))))))

(defn address-choice
  "Pick the address: the named label, else the only configured one, else ask the user."
  [addresses label]
  (cond
    (some? label) (if-let [address (first (filter #(= (str/lower-case label) (str/lower-case (str (:label %))))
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
