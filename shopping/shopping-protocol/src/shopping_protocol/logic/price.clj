(ns shopping-protocol.logic.price)

(def ^:private cents 2)

(defn- money
  "Round an amount to cents."
  [amount]
  (.setScale (bigdec amount) cents java.math.RoundingMode/HALF_UP))

(defn- refuse-price
  "Throw for a price field that is not a usable amount."
  [field value]
  (throw (ex-info (str "Not a usable price field: " (name field)) {:reason :invalid-price :field field :value value})))

(defn- positive-amount
  "A price that must be a positive number."
  [field value]
  (if (and (number? value) (pos? value)) (bigdec value) (refuse-price field value)))

(defn- extra-amount
  "A shipping or tax amount: absent means zero, negative is refused."
  [field value]
  (cond (nil? value) 0M
        (and (number? value) (not (neg? value))) (bigdec value)
        :else (refuse-price field value)))

(defn- item-count
  "A count that must be a positive whole number; absent means one."
  [field value]
  (cond (nil? value) 1
        (and (integer? value) (pos? value)) value
        :else (refuse-price field value)))

(defn- method-total
  "Total and unit cost for one payment method's unit price."
  [unit-price quantity extras units]
  (let [total (money (+ (* unit-price quantity) extras))]
    {:total total
     :unit-cost (.divide total (bigdec (* quantity units)) cents java.math.RoundingMode/HALF_UP)}))

(defn order-totals
  "Card (1x) and Pix totals of an offer, with shipping, import taxes and unit cost."
  [{:keys [card-price pix-price quantity shipping import-taxes units-per-pack currency]}]
  (let [card-price (positive-amount :card-price card-price)
        pix-price (some->> pix-price (positive-amount :pix-price))
        quantity (item-count :quantity quantity)
        units (item-count :units-per-pack units-per-pack)
        extras (+ (extra-amount :shipping shipping) (extra-amount :import-taxes import-taxes))
        card (method-total card-price quantity extras units)
        pix (some-> pix-price (method-total quantity extras units))]
    {:currency currency
     :card card
     :pix pix
     :pix-saving (some->> pix :total (- (:total card)) money)}))

(defn- method-within
  "Mark whether one payment method's total fits the maximum."
  [maximum method]
  (some-> method (assoc :within-max? (<= (:total method) maximum))))

(defn budget-verdict
  "Compare the totals with the user's maximum in its currency; the card total decides."
  [{:keys [card pix currency] :as totals} {:keys [max-total max-currency]}]
  (cond
    (nil? max-total) (assoc totals :verdict :confirm-prices-with-user)
    (or (nil? currency) (nil? max-currency)) (assoc totals :verdict :missing-currency)
    (not= currency max-currency) (assoc totals :verdict :currency-mismatch :max-currency max-currency)
    :else (let [maximum (money max-total)
                card (method-within maximum card)]
            (cond-> (assoc totals :card card :pix (method-within maximum pix) :maximum maximum)
              (:within-max? card) (assoc :verdict :within-max)
              (not (:within-max? card)) (assoc :verdict :over-max :over-by (money (- (:total card) maximum)))))))
