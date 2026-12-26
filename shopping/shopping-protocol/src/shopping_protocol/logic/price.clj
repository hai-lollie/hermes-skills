(ns shopping-protocol.logic.price
  (:require [shopping-protocol.logic.money :as money])
  (:import [java.math RoundingMode]))

(defn- refuse-price
  "Throw for a price field that is not a usable amount."
  [field value]
  (throw (ex-info (str "Not a usable price field: " (name field)) {:reason :invalid-price :field field :value value})))

(defn- positive-amount
  "A price that must be a positive, finite decimal amount."
  [field value]
  (if (and (money/amount? value) (pos? value)) (bigdec value) (refuse-price field value)))

(defn- extra-amount
  "A shipping or tax amount: absent means zero, negative or non-finite is refused."
  [field value]
  (cond (nil? value) 0M
        (and (money/amount? value) (not (neg? value))) (bigdec value)
        :else (refuse-price field value)))

(defn- item-count
  "A count that must be a positive whole number; absent means one."
  [field value]
  (cond (nil? value) 1
        (and (integer? value) (pos? value)) value
        :else (refuse-price field value)))

(defn- method-total
  "Total and unit cost for one payment method's unit price, keeping the exact total."
  [unit-price quantity extras units]
  (let [exact (+ (* unit-price quantity) extras)
        total (money/cents exact)]
    {:total total
     :unit-cost (.divide total (bigdec (* quantity units)) 2 RoundingMode/HALF_UP)
     ::exact-total exact}))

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
    {:currency (some->> currency (money/checked-currency :currency))
     :card card
     :pix pix
     :pix-saving (some->> pix :total (- (:total card)) money/cents)}))

(defn- shown
  "A payment method's totals as shown to the user, without the exact total."
  [method]
  (some-> method (dissoc ::exact-total)))

(defn- method-within
  "Mark whether one payment method's exact total fits the maximum."
  [maximum method]
  (some-> method (assoc :within-max? (<= (::exact-total method) maximum)) shown))

(defn budget-verdict
  "Compare the exact totals with the user's maximum in its currency; the card total decides."
  [{:keys [card pix currency] :as totals} {:keys [max-total max-currency]}]
  (let [shown-totals (-> totals (update :card shown) (update :pix shown))
        max-currency (some->> max-currency (money/checked-currency :max-currency))]
    (cond
      (nil? max-total) (assoc shown-totals :verdict :confirm-prices-with-user)
      (not (money/amount? max-total)) (refuse-price :max-total max-total)
      (or (nil? currency) (nil? max-currency)) (assoc shown-totals :verdict :missing-currency)
      (not= currency max-currency) (assoc shown-totals :verdict :currency-mismatch :max-currency max-currency)
      :else (let [maximum (money/decimal max-total)
                  excess (- (::exact-total card) maximum)]
              (cond-> (assoc shown-totals :card (method-within maximum card) :pix (method-within maximum pix)
                             :maximum maximum)
                (not (pos? excess)) (assoc :verdict :within-max)
                (pos? excess) (assoc :verdict :over-max :over-by (.setScale excess 2 RoundingMode/UP)))))))
