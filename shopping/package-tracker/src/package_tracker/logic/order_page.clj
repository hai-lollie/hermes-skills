(ns package-tracker.logic.order-page
  (:require [clojure.string :as str]
            [package-tracker.logic.page :as page]))

(def ^:private addable-statuses
  #{:order-confirmed :label-created :shipped :in-transit :delayed})

(def ^:private product-limit 60)

(def ^:private note-limit 500)

(defn- shop-key
  "A shop name without case or outer spaces, for comparison only."
  [shop]
  (when (string? shop)
    (str/lower-case (str/trim shop))))

(defn listed-shop
  "The listed spelling of a shop that sends no mail, or nil when it is not listed."
  [shops shop]
  (when-let [wanted (shop-key shop)]
    (first (filter #(= wanted (shop-key %)) shops))))

(defn- page-id?
  "Whether a value is an order or parcel ID that can be joined into one key."
  [value]
  (boolean (and (string? value) (re-matches #"[^\s/]{1,80}" value))))

(defn- order-problems
  "Each unusable field of an order page, with what it must be."
  [shops {:keys [merchant order parcel product status eta page note]}]
  [(when-not (listed-shop shops merchant)
     [:merchant "must be a shop listed in :no-mail-merchants, in config.local.edn"])
   (when-not (page-id? order)
     [:order "must be the order ID as quoted text, without spaces or slashes"])
   (when-not (page-id? parcel)
     [:parcel "must be the parcel's own ID as quoted text, also when the order has only one"])
   (when-not (page/short-text? product product-limit)
     [:product (str "must be a short name of at most " product-limit " characters")])
   (when-not (addable-statuses status)
     [:status (str "must be one of " (str/join ", " (sort addable-statuses))
                   "; add a parcel out for delivery as :in-transit, then run :confirm-out-for-delivery")])
   (when-not (or (nil? eta) (page/iso-date? eta))
     [:eta "must be a date such as 2027-01-31, or left out"])
   (when-not (page/link? page #{"https"})
     [:page "must be the parcel's own https address"])
   (when-not (or (nil? note) (page/short-text? note note-limit))
     [:note (str "must be one line of at most " note-limit " characters, or left out")])])

(defn order-parcel
  "The parcel a signed-in order page shows, refused unless every field is usable."
  [shops {:keys [merchant order parcel product status eta] :as page-order} read-at]
  (page/usable page-order (order-problems shops page-order))
  (cond-> {:merchant (listed-shop shops merchant)
           :order-id (str order "/" parcel)
           :product-name product
           :status status
           :status-source :official-marketplace
           :status-confirmed-at read-at
           :status-sent-at read-at
           :sent-at read-at}
    eta (assoc :estimated-delivery eta)))
