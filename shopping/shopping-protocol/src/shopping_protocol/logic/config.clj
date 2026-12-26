(ns shopping-protocol.logic.config
  (:require [clojure.string :as str]
            [shopping-protocol.logic.address :as address]
            [shopping-protocol.logic.letter-case :as letter-case]
            [shopping-protocol.logic.money :as money]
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

(defn- list-problem
  "The problem with a list key that is missing, empty or not a vector, else nil."
  [k value]
  (cond (or (nil? value) (and (vector? value) (empty? value))) (problem [k] :required)
        (not (vector? value)) (problem [k] :not-a-vector)))

(defn- non-map-problems
  "Problems for list entries that are not maps, named by position."
  [k entries]
  (vec (keep-indexed (fn [index entry] (when-not (map? entry) (problem [k index] :not-a-map))) entries)))

(defn- map-list-problems
  "Shape problems of a list of maps: missing, not a vector, or entries that are not maps."
  [k entries]
  (if-let [shape (list-problem k entries)] [shape] (non-map-problems k entries)))

(defn- password-problems
  "Problems with the ordered list of password systems."
  [systems]
  (if-let [shape (list-problem :password-systems systems)]
    [shape]
    (if (not-every? password-systems systems) [(problem [:password-systems] :unknown-password-system)] [])))

(defn- site-name?
  "True for a bare site name of at most 253 characters whose labels have at most 63."
  [entry]
  (boolean (and (string? entry) (<= (count entry) 253) (re-matches site-name entry)
                (every? #(<= (count %) 63) (str/split entry #"\.")))))

(defn- allowlist-problems
  "Problems with the site allowlist: missing, not a vector, or entries that are not sites."
  [allowlist]
  (if-let [shape (list-problem :site-allowlist allowlist)]
    [shape]
    (keep-indexed (fn [index entry]
                    (when-not (site-name? entry)
                      (problem [:site-allowlist index] :not-a-site-name)))
                  allowlist)))

(def ^:private mcp-name #"[A-Za-z0-9_.-]{1,64}")

(defn- mcp-name?
  "True for an MCP server or tool name: 1 to 64 letters, digits, dots, dashes, underscores."
  [value]
  (boolean (and (string? value) (re-matches mcp-name value))))

(defn- tool-problems
  "Problems with a bank MCP's tools: a non-empty vector of distinct names, by position."
  [key-path tools]
  (if (and (vector? tools) (seq tools))
    (cond-> (vec (keep-indexed (fn [index tool]
                                 (when-not (mcp-name? tool) (problem (conj key-path index) :not-an-mcp-name)))
                               tools))
      (not (apply distinct? tools)) (conj (problem key-path :duplicate-tools)))
    [(problem key-path :not-a-tool-list)]))

(defn- bank-mcp-problems
  "Problems with a card's optional bank MCP: a map of a server name and its tool names only."
  [key-path bank-mcp]
  (cond
    (nil? bank-mcp) []
    (not (map? bank-mcp)) [(problem key-path :not-a-map)]
    (seq (dissoc bank-mcp :server :tools)) [(problem key-path :unknown-keys)]
    :else (let [{:keys [server tools]} bank-mcp]
            (vec (concat (when-not (mcp-name? server) [(problem (conj key-path :server) :not-an-mcp-name)])
                         (tool-problems (conj key-path :tools) tools))))))

(defn- card-problems
  "Problems with one configured card: ending, monthly cap, cap currency and bank MCP."
  [index {:keys [ending max-spend-month max-spend-currency bank-mcp] :as card}]
  (let [at #(vector :credit-cards index %)]
    (cond-> []
      (not (and (string? ending) (re-matches #"\d{4}" ending))) (conj (problem (at :ending) :not-four-digits))
      (and (some? max-spend-month) (not (and (money/amount? max-spend-month) (pos? max-spend-month))))
      (conj (problem (at :max-spend-month) :not-a-positive-amount))
      (and (some? max-spend-month) (not (money/currency-code? max-spend-currency)))
      (conj (problem (at :max-spend-currency) :not-a-currency-code))
      (contains? card :bank-use-mcp) (conj (problem (at :bank-use-mcp) :replaced-by-bank-mcp))
      :always (into (bank-mcp-problems (at :bank-mcp) bank-mcp)))))

(defn- cards-problems
  "Problems with the configured cards: their shape, each card, and repeated endings."
  [cards]
  (or (seq (map-list-problems :credit-cards cards))
      (cond-> (vec (mapcat card-problems (range) cards))
        (not (apply distinct? (map :ending cards))) (conj (problem [:credit-cards] :duplicate-endings)))))

(def ^:private address-keys (cons :label address/fields))

(def ^:private required-address-keys #{:label :street :number :city :postcode})

(defn- address-problems
  "Problems with one address: required, unreadable or unknown fields, a leftover :matches."
  [index entry]
  (let [at #(vector :delivery-addresses index %)]
    (cond-> (vec (keep (fn [k]
                         (cond (not (contains? entry k)) (when (required-address-keys k) (problem (at k) :required))
                               (not (address/field-text? (get entry k))) (problem (at k) :not-text)))
                       address-keys))
      (contains? entry :matches) (conj (problem (at :matches) :replaced-by-fields))
      (seq (apply dissoc entry :matches address-keys)) (conj (problem [:delivery-addresses index] :unknown-keys)))))

(defn- addresses-problems
  "Problems with the delivery addresses: their shape, each one's fields, repeated labels."
  [addresses]
  (or (seq (map-list-problems :delivery-addresses addresses))
      (cond-> (vec (mapcat address-problems (range) addresses))
        (not (apply distinct? (map #(let [label (:label %)] (when (string? label) (letter-case/lower label)))
                                   addresses)))
        (conj (problem [:delivery-addresses] :duplicate-labels)))))

(def ^:private max-word-length 200)

(defn- word-map-problems
  "Problems of a map from full words to abbreviation vectors, entries named by position."
  [full-words key-path word-map]
  (if (map? word-map)
    (keep-indexed (fn [index [full-word variants]]
                    (cond
                      (not (and (address/word-text? full-word) (vector? variants)
                                (every? address/word-text? variants)))
                      (problem (conj key-path index) :not-a-word-set)
                      (some #(< max-word-length (count %)) (cons full-word variants))
                      (problem (conj key-path index) :too-long)
                      (let [own (address/phrase-words full-word)]
                        (some #(contains? full-words %) (remove #{own} (map address/phrase-words variants))))
                      (problem (conj key-path index) :another-full-word)))
                  word-map)
    [(problem key-path :not-a-map)]))

(defn- states-problems
  "Problems of the state names: a map of one word map per country, named by keyword or text."
  [full-words key-path states]
  (if (map? states)
    (apply concat (map-indexed (fn [index [country word-map]]
                                 (if (or (keyword? country) (string? country))
                                   (word-map-problems full-words (conj key-path index) word-map)
                                   [(problem (conj key-path index) :not-a-country-name)]))
                               states))
    [(problem key-path :not-a-map)]))

(defn- full-words
  "Every full word or phrase of the address words, as the words the address reader compares."
  [{:keys [words states countries]}]
  (let [word-maps (filter map? (concat [words countries] (when (map? states) (vals states))))]
    (set (map address/phrase-words (filter string? (mapcat keys word-maps))))))

(defn- address-words-problems
  "Problems with set address words: word maps for all fields, per country for states."
  [settings]
  (let [address-words (:address-words settings)
        part-problems (fn [k problems-of-part]
                        (when (contains? address-words k)
                          (problems-of-part (full-words address-words) [:address-words k] (get address-words k))))]
    (cond
      (not (contains? settings :address-words)) []
      (not (map? address-words)) [(problem [:address-words] :not-a-map)]
      (seq (dissoc address-words :words :states :countries)) [(problem [:address-words] :unknown-keys)]
      :else (concat (part-problems :words word-map-problems)
                    (part-problems :states states-problems)
                    (part-problems :countries word-map-problems)))))

(defn- united-words
  "A word map whose words keep every shipped abbreviation and gain the user's."
  [shipped merged]
  (if (and (map? shipped) (map? merged))
    (merge-with (fn [shipped-variants variants]
                  (if (and (vector? shipped-variants) (vector? variants))
                    (vec (distinct (concat shipped-variants variants)))
                    variants))
                shipped merged)
    merged))

(defn with-shipped-address-words
  "The settings with the user's abbreviations added to the shipped ones, never replacing."
  [settings shipped]
  (let [address-words (:address-words settings)]
    (if (map? address-words)
      (let [{:keys [words states countries]} address-words]
        (assoc settings :address-words
               (cond-> address-words
                 words (assoc :words (united-words (:words shipped) words))
                 (map? states) (assoc :states (reduce-kv #(assoc %1 %2 (united-words (get-in shipped [:states %2]) %3))
                                                         {} states))
                 countries (assoc :countries (united-words (:countries shipped) countries)))))
      settings)))

(defn- card-field-entry-problems
  "Problems with one card-field entry: a site off the allowlist, bad page or field origin."
  [allowlist position [card-site card-field]]
  (if-not (map? card-field)
    [(problem [:card-fields position] :not-a-map)]
    (let [{:keys [page-origins field-origin]} card-field]
      (concat
       (cond
         (not (and (string? card-site) (site/allowlist-entry allowlist card-site)))
         [(problem [:card-fields position] :not-on-allowlist)]
         (not (and (sequential? page-origins) (seq page-origins)))
         [(problem [:card-fields position :page-origins] :required)]
         :else
         (keep-indexed (fn [index origin]
                         (some->> (site/page-origin-problem allowlist card-site origin)
                                  (problem [:card-fields position :page-origins index])))
                       page-origins))
       (when-not (site/https-origin? field-origin)
         [(problem [:card-fields position :field-origin] :not-an-https-origin)])))))

(defn- card-field-problems
  "Card-code field problems: a map of entries, each named by position."
  [allowlist card-fields]
  (cond
    (nil? card-fields) []
    (not (map? card-fields)) [(problem [:card-fields] :not-a-map)]
    :else (apply concat (map-indexed #(card-field-entry-problems allowlist %1 %2) card-fields))))

(defn- seller-problems
  "Problems with the seller thresholds: whole-number sales counts and a 0 to 5 star rating."
  [{:keys [min-sales prior-sales min-stars]}]
  (cond-> []
    (not (and (integer? min-sales) (<= 0 min-sales))) (conj (problem [:seller :min-sales] :not-a-count))
    (not (and (integer? prior-sales) (<= 1 prior-sales))) (conj (problem [:seller :prior-sales] :not-a-positive-count))
    (not (and (money/amount? min-stars) (<= 0 min-stars 5))) (conj (problem [:seller :min-stars] :not-a-star-rating))))

(defn- timing-problems
  "Problems with the reply window and reservation hours, including a yes outliving its hold."
  [minutes hours]
  (let [minutes-ok? (and (integer? minutes) (<= 1 minutes 1440))
        hours-ok? (and (integer? hours) (<= 1 hours 168))]
    (cond-> []
      (not minutes-ok?) (conj (problem [:waiting-time-user-reply] :not-1-to-1440-minutes))
      (not hours-ok?) (conj (problem [:reservation-hours] :not-1-to-168-hours))
      (and minutes-ok? hours-ok? (< (* 60 hours) minutes))
      (conj (problem [:waiting-time-user-reply] :approval-outlives-reservation)))))

(defn problems
  "What the user still has to set or fix in the merged config, each named by key path."
  [{:keys [site-allowlist credit-cards delivery-addresses waiting-time-user-reply reservation-hours ledger-file
           timezone]
    :as settings}]
  (vec (concat (password-problems (:password-systems settings))
               (allowlist-problems site-allowlist)
               (cards-problems credit-cards)
               (addresses-problems delivery-addresses)
               (address-words-problems settings)
               (card-field-problems site-allowlist (:card-fields settings))
               (seller-problems (:seller settings))
               (timing-problems waiting-time-user-reply reservation-hours)
               (when (or (not (string? ledger-file)) (str/blank? ledger-file))
                 [(problem [:ledger-file] :required)])
               (cond (nil? timezone) [(problem [:timezone] :required)]
                     (not (timezone? timezone)) [(problem [:timezone] :unknown-timezone)]))))
