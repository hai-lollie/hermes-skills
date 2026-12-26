(ns shopping-protocol.logic.seller)

(def ^:private tier-order {:site-itself 0 :official-store 1 :marketplace-seller 2})

(def ^:private flag-severity {:low-volume 1 :unknown-reputation 2 :low-rating 3})

(defn- tier
  "Who sells: the site itself, an official store or another marketplace seller."
  [{:keys [site-itself? official-store?]}]
  (cond site-itself? :site-itself
        official-store? :official-store
        :else :marketplace-seller))

(defn- reputation-flags
  "Warnings about a seller's sales volume and rating; the site itself has none."
  [{:keys [sales stars] :as candidate} {:keys [min-sales min-stars]}]
  (if (= :site-itself (tier candidate))
    []
    (cond
      (or (nil? sales) (nil? stars)) [:unknown-reputation]
      (< stars min-stars) [:low-rating]
      (< sales min-sales) [:low-volume]
      :else [])))

(defn- ranking-key
  "Sort key: seller tier, worst flag, then higher rating and more sales first."
  [{:keys [flags stars sales] :as candidate}]
  [(tier-order (tier candidate))
   (reduce max 0 (map flag-severity flags))
   (- (or stars 0))
   (- (or sales 0))])

(defn ranking
  "Order sellers by trust: site, official stores, then volume-backed ratings, with flags."
  [sellers thresholds]
  (->> sellers
       (map #(assoc % :flags (reputation-flags % thresholds)))
       (sort-by ranking-key)
       vec))
