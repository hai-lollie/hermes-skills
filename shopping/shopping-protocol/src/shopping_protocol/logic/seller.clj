(ns shopping-protocol.logic.seller
  (:require [shopping-protocol.logic.money :as money]))

(def ^:private tier-order {:site-itself 0 :official-store 1 :marketplace-seller 2})

(def ^:private flag-severity {:low-volume 1 :unknown-reputation 2 :low-rating 3 :invalid-reputation 4})

(defn- tier
  "Who sells: the site itself, an official store or another marketplace seller."
  [{:keys [site-itself? official-store?]}]
  (cond (true? site-itself?) :site-itself
        (true? official-store?) :official-store
        :else :marketplace-seller))

(defn- boolean-flags?
  "True when the store flags are absent or booleans."
  [{:keys [site-itself? official-store?]}]
  (every? #(or (nil? %) (boolean? %)) [site-itself? official-store?]))

(defn- possible-sales?
  "True for a finite, non-negative number of sales."
  [sales]
  (and (money/amount? sales) (not (neg? sales))))

(defn- possible-stars?
  "True for a finite star rating from 0 to 5."
  [stars]
  (and (money/amount? stars) (<= 0 stars 5)))

(defn- possible-reputation?
  "True for a possible number of sales and a possible star rating, both given."
  [{:keys [sales stars]}]
  (and (possible-sales? sales) (possible-stars? stars)))

(defn- impossible-numbers?
  "True when a sales count or star rating that is given cannot be real."
  [{:keys [sales stars]}]
  (or (and (some? sales) (not (possible-sales? sales))) (and (some? stars) (not (possible-stars? stars)))))

(defn- reputation-flags
  "Warnings about a seller's sales volume and rating; the site itself has none."
  [{:keys [sales stars] :as candidate} {:keys [min-sales min-stars]}]
  (cond
    (or (not (boolean-flags? candidate)) (impossible-numbers? candidate)) [:invalid-reputation]
    (= :site-itself (tier candidate)) []
    (or (nil? sales) (nil? stars)) [:unknown-reputation]
    (< stars min-stars) [:low-rating]
    (< sales min-sales) [:low-volume]
    :else []))

(defn- weighted-stars
  "The rating pulled toward the minimum by prior sales, in doubles; few sales weigh less."
  [{:keys [sales stars] :as candidate} {:keys [prior-sales min-stars]}]
  (if (possible-reputation? candidate)
    (/ (+ (* (double sales) (double stars)) (* (double prior-sales) (double min-stars)))
       (+ (double sales) (double prior-sales)))
    0.0))

(defn- ranking-key
  "Sort key: impossible reputations last, then tier, worst flag, weighted rating and sales."
  [{:keys [flags sales] :as candidate} thresholds]
  [(if (some #{:invalid-reputation} flags) 1 0)
   (tier-order (tier candidate))
   (reduce max 0 (map flag-severity flags))
   (- (weighted-stars candidate thresholds))
   (- (if (possible-reputation? candidate) sales 0))])

(defn ranking
  "Order sellers by trust: site, official stores, then volume-backed ratings, with flags."
  [sellers thresholds]
  (->> sellers
       (map #(assoc % :flags (reputation-flags % thresholds)))
       (sort-by #(ranking-key % thresholds))
       vec))
