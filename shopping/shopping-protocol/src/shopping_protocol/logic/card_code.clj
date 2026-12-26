(ns shopping-protocol.logic.card-code
  (:require [clojure.string :as str]
            [shopping-protocol.logic.choice :as choice]
            [shopping-protocol.logic.site :as site]))

(defn- refusal
  "A refused fill request with its reason and details."
  [reason details]
  (merge {:status :refused :reason reason} details))

(defn fill-request
  "Build the card-code fill request for a site and card from config, or say what stops it."
  [{:keys [site-allowlist credit-cards card-fields]} {:keys [site card-ending purpose]}]
  (let [card-field (get card-fields site)
        {:keys [status card] :as card-choice} (choice/card-choice credit-cards card-ending)
        {:keys [vault item]} (:proton-pass-item card)]
    (cond
      (or (nil? purpose) (str/blank? purpose)) (refusal :missing-purpose {})
      (nil? card-field) (refusal :card-field-not-configured {:site site})
      (nil? (site/allowlist-entry site-allowlist site)) (refusal :not-on-allowlist {:site site})
      (not= :chosen status) card-choice
      (not (and vault item)) (refusal :card-item-not-configured {:card-ending (:ending card)})
      :else {:status :ready
             :request {:vault vault :item item :card-ending (:ending card)
                       :page-origin (:page-origins card-field) :field-origin (:field-origin card-field)
                       :selector (:selector card-field) :purpose purpose}})))
