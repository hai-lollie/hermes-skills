(ns shopping-protocol.logic.seller)

(def ^:private tier-order {:site-itself 0 :official-store 1 :marketplace-seller 2})

(def ^:private flag-severity {:low-volume 1 :unknown-reputation 2 :low-rating 3 :invalid-reputation 4})

(defn- tier
  "Who sells: the site itself, an official store or another marketplace seller."
  [{:keys [site-itself? official-store?]}]
  (cond site-itself? :site-itself
        official-store? :official-store
        :else :marketplace-seller))

(defn- possible-reputation?
  "True for a non-negative number of sales and a star rating from 0 to 5."
  [{:keys [sales stars]}]
  (and (number? sales) (number? stars) (not (neg? sales)) (<= 0 stars 5)))

(defn- reputation-flags
  "Warnings about a seller's sales volume and rating; the site itself has none."
  [{:keys [sales stars] :as candidate} {:keys [min-sales min-stars]}]
  (cond
    (= :site-itself (tier candidate)) []
    (or (nil? sales) (nil? stars)) [:unknown-reputation]
    (not (possible-reputation? candidate)) [:invalid-reputation]
    (< stars min-stars) [:low-rating]
    (< sales min-sales) [:low-volume]
    :else []))

(defn- weighted-stars
  "The rating pulled toward the minimum by prior sales, so few sales weigh less."
  [{:keys [sales stars] :as candidate} {:keys [prior-sales min-stars]}]
  (if (possible-reputation? candidate)
    (/ (+ (* sales stars) (* prior-sales min-stars)) (+ sales prior-sales))
    0))

(defn- ranking-key
  "Sort key: impossible reputations last, then tier, worst flag, weighted rating and sales."
  [{:keys [flags sales] :as candidate} thresholds]
  [(if (some #{:invalid-reputation} flags) 1 0)
   (tier-order (tier candidate))
   (reduce max 0 (map flag-severity flags))
   (- (weighted-stars candidate thresholds))
   (- (if (number? sales) sales 0))])

(defn ranking
  "Order sellers by trust: site, official stores, then volume-backed ratings, with flags."
  [sellers thresholds]
  (->> sellers
       (map #(assoc % :flags (reputation-flags % thresholds)))
       (sort-by #(ranking-key % thresholds))
       vec))
