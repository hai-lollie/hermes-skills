(ns shopping-protocol.logic.price)

(def ^:private cents 2)

(defn- money [amount]
  (.setScale (bigdec amount) cents java.math.RoundingMode/HALF_UP))

(defn- refuse-price! [field value]
  (throw (ex-info (str "Not a usable price field: " (name field)) {:reason :invalid-price :field field :value value})))

(defn- positive-amount! [field value]
  (if (and (number? value) (pos? value)) (bigdec value) (refuse-price! field value)))

(defn- extra-amount! [field value]
  (cond (nil? value) 0M
        (and (number? value) (not (neg? value))) (bigdec value)
        :else (refuse-price! field value)))

(defn- count! [field value]
  (cond (nil? value) 1
        (and (integer? value) (pos? value)) value
        :else (refuse-price! field value)))

(defn- method-total [unit-price quantity extras units]
  (let [total (money (+ (* unit-price quantity) extras))]
    {:total total
     :unit-cost (money (/ total (* quantity units)))}))

(defn order-totals
  "Card (1x) and Pix totals of one offer, with shipping, import taxes and the cost per unit."
  [{:keys [card-price pix-price quantity shipping import-taxes units-per-pack]}]
  (let [card-price (positive-amount! :card-price card-price)
        pix-price (some->> pix-price (positive-amount! :pix-price))
        quantity (count! :quantity quantity)
        units (count! :units-per-pack units-per-pack)
        extras (+ (extra-amount! :shipping shipping) (extra-amount! :import-taxes import-taxes))
        card (method-total card-price quantity extras units)
        pix (some-> pix-price (method-total quantity extras units))]
    {:card card
     :pix pix
     :pix-saving (some->> pix :total (- (:total card)) money)}))

(defn- method-within [maximum method]
  (some-> method (assoc :within-max? (<= (:total method) maximum))))

(defn budget-verdict
  "Compare the totals with the user's maximum. The card total decides, because the card pays."
  [{:keys [card pix] :as totals} maximum]
  (if (nil? maximum)
    (assoc totals :verdict :confirm-prices-with-user)
    (let [maximum (money maximum)
          card (method-within maximum card)]
      (cond-> (assoc totals :card card :pix (method-within maximum pix) :maximum maximum)
        (:within-max? card) (assoc :verdict :within-max)
        (not (:within-max? card)) (assoc :verdict :over-max :over-by (money (- (:total card) maximum)))))))
