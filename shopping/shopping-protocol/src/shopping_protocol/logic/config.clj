(ns shopping-protocol.logic.config
  (:require [clojure.string :as str]
            [shopping-protocol.logic.money :as money]
            [shopping-protocol.logic.public-suffix :as public-suffix]
            [shopping-protocol.logic.site :as site])
  (:import [java.time ZoneId]))

(def password-systems #{:proton-pass :hermes-vault})

(def ^:private site-name #"(?i)(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.)+[a-z](?:[a-z0-9-]*[a-z0-9])?")

(defn- problem
  "One config problem: the key path and what is wrong with it."
  [key-path kind]
  {:key key-path :problem kind})

(defn- timezone?
  "True when the text names a time zone the JVM knows."
  [zone]
  (try (ZoneId/of (str zone)) true
       (catch Exception _ false)))

(defn- password-problems
  "Problems with the ordered list of password systems."
  [systems]
  (cond (empty? systems) [(problem [:password-systems] :required)]
        (not-every? password-systems systems) [(problem [:password-systems] :unknown-password-system)]
        :else []))

(defn- site-name?
  "True for a bare site name of at most 253 characters whose labels have at most 63."
  [entry]
  (boolean (and (string? entry) (<= (count entry) 253) (re-matches site-name entry)
                (every? #(<= (count %) 63) (str/split entry #"\.")))))

(defn- allowlist-problems
  "Problems with the site allowlist: empty, not bare site names, or public suffixes."
  [allowlist suffixes]
  (if (empty? allowlist)
    [(problem [:site-allowlist] :required)]
    (keep-indexed (fn [index entry]
                    (cond (not (site-name? entry))
                          (problem [:site-allowlist index] :not-a-site-name)
                          (public-suffix/public-suffix? suffixes entry)
                          (problem [:site-allowlist index] :public-suffix)))
                  allowlist)))

(defn- card-problems
  "Problems with one configured card: ending, monthly cap, cap currency and bank flag."
  [index {:keys [ending max-spend-month max-spend-currency bank-use-mcp]}]
  (let [at #(vector :credit-cards index %)]
    (cond-> []
      (not (and (string? ending) (re-matches #"\d{4}" ending))) (conj (problem (at :ending) :not-four-digits))
      (and (some? max-spend-month) (not (and (money/amount? max-spend-month) (pos? max-spend-month))))
      (conj (problem (at :max-spend-month) :not-a-positive-amount))
      (and (some? max-spend-month) (not (and (string? max-spend-currency) (re-matches #"[A-Z]{3}" max-spend-currency))))
      (conj (problem (at :max-spend-currency) :not-a-currency-code))
      (not (boolean? bank-use-mcp)) (conj (problem (at :bank-use-mcp) :not-a-boolean)))))

(defn- cards-problems
  "Problems with the configured cards, including two cards sharing an ending."
  [cards]
  (if (empty? cards)
    [(problem [:credit-cards] :required)]
    (cond-> (vec (mapcat card-problems (range) cards))
      (not (apply distinct? (map :ending cards))) (conj (problem [:credit-cards] :duplicate-endings)))))

(defn- addresses-problems
  "Problems with the delivery addresses: missing text or repeated labels."
  [addresses]
  (if (empty? addresses)
    [(problem [:delivery-addresses] :required)]
    (cond-> (vec (keep-indexed (fn [index {:keys [matches]}]
                                 (when (or (not (string? matches)) (str/blank? matches))
                                   (problem [:delivery-addresses index :matches] :required)))
                               addresses))
      (not (apply distinct? (map #(some-> % :label str/lower-case) addresses)))
      (conj (problem [:delivery-addresses] :duplicate-labels)))))

(defn- card-field-problems
  "Card-code field problems by position: a site off the allowlist, no or a bad page origin."
  [allowlist card-fields suffixes]
  (apply concat
         (map-indexed
          (fn [position [card-site {:keys [page-origins]}]]
            (cond
              (not (and (string? card-site) (site/allowlist-entry allowlist card-site)))
              [(problem [:card-fields position] :not-on-allowlist)]
              (not (and (sequential? page-origins) (seq page-origins)))
              [(problem [:card-fields position :page-origins] :required)]
              :else
              (keep-indexed (fn [index origin]
                              (when-not (:allowed? (site/purchase-verdict allowlist suffixes origin))
                                (problem [:card-fields position :page-origins index] :page-origin-not-allowlisted)))
                            page-origins)))
          card-fields)))

(defn- seller-problems
  "Problems with the seller thresholds: whole-number sales counts and a 0 to 5 star rating."
  [{:keys [min-sales prior-sales min-stars]}]
  (cond-> []
    (not (and (integer? min-sales) (<= 0 min-sales))) (conj (problem [:seller :min-sales] :not-a-count))
    (not (and (integer? prior-sales) (<= 1 prior-sales))) (conj (problem [:seller :prior-sales] :not-a-positive-count))
    (not (and (money/amount? min-stars) (<= 0 min-stars 5))) (conj (problem [:seller :min-stars] :not-a-star-rating))))

(defn problems
  "What the user still has to set or fix in the merged config, each named by key path."
  [{:keys [site-allowlist credit-cards delivery-addresses waiting-time-user-reply ledger-file timezone]
    :as settings}
   suffixes]
  (vec (concat (password-problems (:password-systems settings))
               (allowlist-problems site-allowlist suffixes)
               (cards-problems credit-cards)
               (addresses-problems delivery-addresses)
               (card-field-problems site-allowlist (:card-fields settings) suffixes)
               (seller-problems (:seller settings))
               (when-not (and (integer? waiting-time-user-reply) (<= 1 waiting-time-user-reply 1440))
                 [(problem [:waiting-time-user-reply] :not-1-to-1440-minutes)])
               (when (or (not (string? ledger-file)) (str/blank? ledger-file))
                 [(problem [:ledger-file] :required)])
               (cond (nil? timezone) [(problem [:timezone] :required)]
                     (not (timezone? timezone)) [(problem [:timezone] :unknown-timezone)]))))

(defn warnings
  "Config facts that do not block buying but the user should know, each named by key path."
  [{:keys [site-allowlist]} suffixes]
  (vec (keep-indexed (fn [index entry]
                       (when (and (string? entry) (public-suffix/suffixes-below? suffixes entry))
                         {:key [:site-allowlist index] :warning :has-public-suffixes-below}))
                     site-allowlist)))
