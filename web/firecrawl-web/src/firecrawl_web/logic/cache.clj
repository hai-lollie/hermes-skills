(ns firecrawl-web.logic.cache
  (:require [clojure.string :as str]
            [clojure.walk :as walk]
            [firecrawl-web.logic.site :as site]
            [firecrawl-web.logic.text :as text])
  (:import [java.net URI]
           [java.security MessageDigest]
           [java.time DateTimeException Duration Instant]))

(def ^:private tracking-parameter
  "Parameters that say where a visitor came from and never change a page."
  #"(?i)(?:utm_.*|gclid|dclid|fbclid|msclkid|yclid|igshid|mc_[ce]id)(?:=.*)?")

(defn- page-address
  "A web address without what does not change its page: host case, tracking and fragment."
  [address]
  (let [uri (URI. address)
        path (.getRawPath uri)
        parameters (remove #(re-matches tracking-parameter %) (str/split (str (.getRawQuery uri)) #"&"))
        fragment (.getRawFragment uri)]
    [(text/lower (.getScheme uri))
     (text/lower (.getHost uri))
     (.getPort uri)
     (if (str/blank? path) "/" path)
     (str/join "&" parameters)
     (when (and fragment (re-find #"^[/!]" fragment)) fragment)]))

(defn- id
  "A short name that is the same for the same parts."
  [parts]
  (let [digest (.digest (MessageDigest/getInstance "SHA-256") (.getBytes (pr-str parts) "UTF-8"))]
    (subs (format "%064x" (BigInteger. 1 digest)) 0 32)))

(defn page-id
  "The name of the saved copy of a page as one country sees it."
  [{:keys [url country max-pages links]}]
  (id [:page (page-address url) country max-pages (boolean links)]))

(defn search-id
  "The name of the saved copy of a search, whatever its spacing and letter case."
  [{:keys [query limit country max-characters since until sites categories source]}]
  (id [:search (text/lower (str/replace (str/trim query) #"\s+" " "))
       limit country max-characters since until (vec (sort sites)) (vec (sort categories)) (#{"papers"} source)]))

(defn manual-id
  "The name of the saved copy of a manual as one country sees it, whatever its final slash."
  [address country]
  (id [:manual (update (page-address address) 3 str/replace #"/+$" "") country]))

(defn manual-ids
  "The saved manuals that hold an address, of one country or any, the closest first."
  [copies address country]
  (let [version #(nth (page-address %) 4)]
    (->> copies
         (filter #(and (= :manual (:kind %))
                       (or (nil? country) (= country (:country %)))
                       (site/under? (:about %) address)
                       (= (version (:about %)) (version address))))
         (sort-by (comp - count :about))
         (mapv :id))))

(defn tool-id
  "The name of the saved result of a tool run with some inputs, in any order."
  [tool options]
  (id [:tool tool (walk/postwalk #(if (map? %) (into (sorted-map) %) %) options)]))

(defn- moment?
  "Tell whether a text names a moment, such as 2026-03-15T12:00:00Z."
  [text]
  (try
    (some? (Instant/parse text))
    (catch DateTimeException _ false)))

(defn described?
  "Tell whether the description of a copy says all that is needed to use it."
  [{:keys [kind saved-at bytes]}]
  (boolean (and (#{:page :search :manual :tool} kind)
                (nat-int? bytes)
                (string? saved-at)
                (moment? saved-at))))

(defn- hours-to-live
  "How long a copy stays fresh: by the closest rule for its site, or else by its kind."
  [{:keys [ttl-hours host-ttl-hours]} {:keys [kind host]}]
  (or (when (= :page kind)
        (->> host-ttl-hours
             (filter (fn [[named _]] (site/of-site? host named)))
             (sort-by (comp count key))
             last
             second))
      (ttl-hours kind)))

(defn age-seconds
  "How long ago a copy was saved."
  [{:keys [saved-at]} ^Instant now]
  (.toSeconds (Duration/between (Instant/parse saved-at) now)))

(defn- seconds-expired
  "How long ago a copy expired; negative while it is fresh."
  [rules entry now]
  (- (age-seconds entry now) (* 3600 (hours-to-live rules entry))))

(defn expired?
  "Tell whether a copy is too old to stand for the page or search itself."
  [rules entry now]
  (<= 0 (seconds-expired rules entry now)))

(defn question-behind
  "The words of the last fresh search that found a page, given copies with the newest first."
  [rules copies address now]
  (let [wanted (pop (page-address address))]
    (some (fn [{:keys [kind about results] :as copy}]
            (when (and (= :search kind)
                       (not (expired? rules copy now))
                       (some #(= wanted (pop (page-address %)))
                             (filter site/host (map :url results))))
              about))
          copies)))

(defn worth-saving?
  "Tell whether a result is kept: any search or manual, and pages from the configured size."
  [{:keys [enabled min-bytes] :as rules} {:keys [kind bytes] :as entry}]
  (and enabled
       (pos? (hours-to-live rules entry))
       (or (not= :page kind) (nil? min-bytes) (<= min-bytes bytes))))

(defn old-copy-may-help?
  "Tell whether a refusal says nothing about the page, so an old copy is better than none."
  [reason]
  (contains? #{:monthly-limit :credit-floor :ledger-unavailable :api-key-unavailable :rate-limited
               :provider-refused :provider-unreachable :unexpected-answer :manual-not-finished
               :no-free-slot}
             reason))

(defn ids-to-remove
  "The copies to delete: long expired ones, then as many as the size limit asks for."
  [{:keys [max-total-bytes keep-expired-hours] :as rules} entries now]
  (let [outdated? #(<= (* 3600 keep-expired-hours) (seconds-expired rules % now))
        kept (remove outdated? entries)
        least-wanted-first (sort-by (juxt #(not (expired? rules % now)) :used-at) kept)]
    (loop [ids (mapv :id (filter outdated? entries))
           excess (- (transduce (map :bytes) + 0 kept) max-total-bytes)
           [{:keys [id bytes]} & others] least-wanted-first]
      (if (and id (pos? excess))
        (recur (conj ids id) (- excess bytes) others)
        ids))))
