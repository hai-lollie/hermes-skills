(ns shopping-protocol.logic.seller)

(def ^:private tier-order {:site-itself 0 :official-store 1 :marketplace-seller 2})

(def ^:private flag-severity {:low-volume 1 :unknown-reputation 2 :low-rating 3})

(defn- tier [{:keys [site-itself? official-store?]}]
  (cond site-itself? :site-itself
        official-store? :official-store
        :else :marketplace-seller))

(defn- reputation-flags [{:keys [sales stars] :as candidate} {:keys [min-sales min-stars]}]
  (if (= :site-itself (tier candidate))
    []
    (cond
      (or (nil? sales) (nil? stars)) [:unknown-reputation]
      (< stars min-stars) [:low-rating]
      (< sales min-sales) [:low-volume]
      :else [])))

(defn- ranking-key [{:keys [flags stars sales] :as candidate}]
  [(tier-order (tier candidate))
   (reduce max 0 (map flag-severity flags))
   (- (or stars 0))
   (- (or sales 0))])

(defn ranking
  "Order sellers by trust: the site itself, official stores, then volume-backed ratings, flagging weak reputations."
  [sellers thresholds]
  (->> sellers
       (map #(assoc % :flags (reputation-flags % thresholds)))
       (sort-by ranking-key)
       vec))
