(ns proton-pass.plugin.card-fill
  (:require [proton-pass.logic.access :as access]
            [proton-pass.logic.card :as card]
            [proton-pass.plugin.browser-fill :as browser-fill]
            [proton-pass.plugin.pass-cli :as pass-cli]))

(def ^:private purpose-max-length
  "Purpose budget that keeps the prefixed audit reason within pass-cli's 300 characters."
  200)

(defn- refuse-malformed-ending
  "Refuse a card ending that is not four digits before the browser or the vault is reached."
  [card-ending]
  (when-not (card/card-ending? card-ending)
    (throw (ex-info "The card ending must be its last four digits" {:reason :invalid-card-ending}))))

(defn- security-code!
  "Read the card item and release its code only when it is the expected card."
  [credentials {:keys [vault item card-ending]} purpose]
  (card/card-security-code (pass-cli/card! credentials {:vault vault :item item}
                                           (str "Fill the card security code: " purpose))
                           card-ending))

(defn fill-card-code!
  "Insert a saved card's security code into the one card field of an open checkout page."
  [credentials {:keys [with-target!]} {:keys [card-ending page-origins field-origin selector purpose] :as request}]
  (let [purpose (access/access-reason purpose purpose-max-length)]
    (refuse-malformed-ending card-ending)
    (with-target!
      #(card/card-code-frame % {:page-origins page-origins :field-origin field-origin})
      (fn [cdp!]
        (browser-fill/fill-secret! cdp! {:origins [field-origin] :parent-origins page-origins :selector selector}
                                   #(security-code! credentials request purpose))))
    {:filled :card-code :card-ending card-ending}))
