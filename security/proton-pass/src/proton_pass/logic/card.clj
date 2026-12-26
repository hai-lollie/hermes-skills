(ns proton-pass.logic.card
  (:require [clojure.string :as str]
            [proton-pass.logic.access :as access]))

(defn saved-card
  "Reduce pass-cli's JSON view of a card item to its last four digits and security code."
  [item-view]
  (let [{number "number" code "verification_number"} (get-in item-view ["item" "content" "content" "CreditCard"])
        digits (str/replace (str number) #"\D" "")]
    {:ending (when (<= 4 (count digits)) (subs digits (- (count digits) 4)))
     :security-code code}))

(defn card-ending?
  "Tell whether a value is a card ending: exactly four digits in a string."
  [ending]
  (boolean (and (string? ending) (re-matches #"\d{4}" ending))))

(defn card-ending-matches?
  "Tell whether a saved card ends in the expected four digits."
  [{:keys [ending]} expected-ending]
  (and (card-ending? expected-ending) (= expected-ending ending)))

(defn card-security-code
  "Return the card's security code, refusing another card or a card without a code."
  [card expected-ending]
  (when-not (card-ending-matches? card expected-ending)
    (throw (ex-info "The saved card does not end in the expected digits" {:reason :wrong-card})))
  (when (str/blank? (:security-code card))
    (throw (ex-info "The saved card has no security code" {:reason :credential-missing})))
  (:security-code card))

(defn card-code-frame
  "Choose the one frame on the field origin whose parent is a page on a checkout origin."
  [targets {:keys [page-origins field-origin]}]
  (let [checkout-origins (set (keep access/origin-label page-origins))
        field (access/origin-label field-origin)
        checkout-pages (set (keep #(when (and (= "page" (:type %)) (checkout-origins (access/origin-label (:url %))))
                                     (:id %))
                                  targets))
        frames (filter #(and (= "iframe" (:type %))
                             (some? field)
                             (= field (access/origin-label (:url %)))
                             (contains? checkout-pages (:parentId %)))
                       targets)]
    (when-not (= 1 (count frames))
      (throw (ex-info "Expected exactly one card security code field"
                      {:reason :card-field-not-found :found (count frames)})))
    (first frames)))
