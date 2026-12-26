(ns shopping-protocol.logic.card-code
  (:require [clojure.string :as str]
            [shopping-protocol.logic.choice :as choice]
            [shopping-protocol.logic.site :as site]))

(defn- refusal
  "A refused fill request with its reason and details."
  [reason details]
  (merge {:status :refused :reason reason} details))

(defn- approved-site?
  "True when the approved order's site has the same allowlist entry as the fill's site."
  [allowlist site {approved :site}]
  (and (string? approved) (= (site/allowlist-entry allowlist site) (site/allowlist-entry allowlist approved))))

(defn fill-request
  "Build the card-code fill request once the final click is allowed, or say what stops it."
  [{:keys [site-allowlist credit-cards card-fields]} {:keys [site card-ending purpose approved-order]} click-verdict
   suffixes]
  (let [card-field (get card-fields site)
        {:keys [status card] :as card-choice} (choice/card-choice credit-cards card-ending)
        {:keys [vault item]} (:proton-pass-item card)]
    (cond
      (not (and (string? purpose) (not (str/blank? purpose)))) (refusal :missing-purpose {})
      (not (true? (:click? click-verdict))) (refusal :not-approved {:click-verdict click-verdict})
      (nil? card-field) (refusal :card-field-not-configured {:site site})
      (nil? (site/allowlist-entry site-allowlist site)) (refusal :not-on-allowlist {:site site})
      (not-every? #(:allowed? (site/purchase-verdict site-allowlist suffixes %)) (:page-origins card-field))
      (refusal :page-origin-not-allowlisted {:site site})
      (not= :chosen status) card-choice
      (not (and vault item)) (refusal :card-item-not-configured {:card-ending (:ending card)})
      (not= (:card-ending approved-order) (:ending card)) (refusal :card-not-approved {:card-ending (:ending card)})
      (not (approved-site? site-allowlist site approved-order)) (refusal :site-not-approved {:site site})
      :else {:status :ready
             :request {:vault vault :item item :card-ending (:ending card)
                       :page-origin (:page-origins card-field) :field-origin (:field-origin card-field)
                       :selector (:selector card-field) :purpose purpose}})))
