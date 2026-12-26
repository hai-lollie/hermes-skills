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

(defn- code-points
  "The Unicode code points of a text, in order."
  [text]
  (seq (.toArray (.codePoints ^String (str text)))))

(defn- foreign-numeral?
  "True for a numeral that is not a decimal digit, such as a Roman IV or a circled 4."
  [code-point]
  (contains? #{(int Character/LETTER_NUMBER) (int Character/OTHER_NUMBER)} (Character/getType (int code-point))))

(defn- ascii-digits
  "The text with every decimal digit of any script written as an ASCII digit."
  [text]
  (apply str (map #(if (Character/isDigit (int %)) (Character/digit (int %) 10) (Character/toString (int %)))
                  (code-points text))))

(defn- plain-text
  "Lower-case NFKD text without accents, with ASCII digits and joined postcodes."
  [text]
  (-> (Normalizer/normalize (ascii-digits text) Normalizer$Form/NFKD)
      (str/replace #"\p{M}" "")
      str/lower-case
      (str/replace #"(\d)[-.](\d)" "$1$2")))

(defn- address-tokens
  "An address's words, letters and numbers in order, any script; a number keeps its letters."
  [text]
  (re-seq #"\d+\p{L}*|\p{L}+" (plain-text text)))

(defn- numeral?
  "True when an address token is a number, with or without letters after it."
  [token]
  (boolean (re-find #"^\d" token)))

(defn- single-letter?
  "True when an address token is one letter of any script, counted by code point."
  [token]
  (and (not (numeral? token)) (= 1 (.codePointCount ^String token 0 (count token)))))

(defn- mark?
  "True for an address number or single letter, the tokens that must keep their labels."
  [token]
  (or (numeral? token) (single-letter? token)))

(defn- labelled-marks
  "How often each number of any length, or single building letter, follows each token."
  [tokens]
  (frequencies (filter (comp mark? second) (map vector tokens (rest tokens)))))

(defn- joined-postcodes
  "Join two neighbouring digit groups that together make a configured postcode."
  [tokens postcodes]
  (reduce (fn [joined token]
            (let [postcode (str (peek joined) token)]
              (if (and (seq joined) (postcodes postcode)) (conj (pop joined) postcode) (conj joined token))))
          [] tokens))

(defn same-address?
  "True when the shown address has the configured tokens and labelled numbers, nothing more."
  [{:keys [matches]} shown]
  (let [wanted (address-tokens matches)
        known (set wanted)
        seen (joined-postcodes (address-tokens shown) (set (filter #(re-matches #"\d{5,}" %) wanted)))]
    (boolean (and (not-any? foreign-numeral? (code-points shown))
                  (some numeral? wanted)
                  (every? (set seen) wanted)
                  (every? known (filter mark? seen))
                  (= (labelled-marks wanted) (labelled-marks (filter known seen)))))))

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
