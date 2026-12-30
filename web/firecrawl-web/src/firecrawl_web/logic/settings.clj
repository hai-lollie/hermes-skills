(ns firecrawl-web.logic.settings
  (:require [clojure.string :as str])
  (:import [java.net URI URISyntaxException]
           [java.time DateTimeException ZoneId]))

(def ^:private lists-that-add-up
  "Settings whose local entries join the public ones instead of replacing them."
  [[:excluded-sites] [:allowed-sites] [:alexandria :deny]])

(defn- overlaid
  "Lay local values over public ones, keeping the public siblings of nested maps."
  [public local]
  (if (and (map? public) (map? local))
    (merge-with overlaid public local)
    local))

(defn- joined
  "Two lists as one, each entry once; a value that is not a list wins, to be refused later."
  [public local]
  (if (and (vector? public) (vector? local))
    (vec (distinct (concat public local)))
    local))

(defn merged
  "The public settings with the local ones laid over them."
  [public local]
  (reduce (fn [settings setting]
            (cond-> settings
              (and (some? (get-in public setting)) (not= ::none (get-in local setting ::none)))
              (assoc-in setting (joined (get-in public setting) (get-in local setting)))))
          (merge-with overlaid public local)
          lists-that-add-up))

(defn- filled-text?
  "Tell whether a value is text with something in it."
  [value]
  (and (string? value) (not (str/blank? value))))

(def ^:private this-machine #{"127.0.0.1" "localhost" "[::1]"})

(defn- key-safe-url?
  "Tell whether an API address is https, or plain http on this machine only."
  [value]
  (and (string? value)
       (try
         (let [uri (URI. value)
               scheme (.getScheme uri)
               host (.getHost uri)]
           (boolean (and host
                         (or (= "https" scheme)
                             (and (= "http" scheme) (contains? this-machine host))))))
         (catch URISyntaxException _ false))))

(defn- command-line?
  "Tell whether a value is a command with its arguments, each a filled text."
  [value]
  (and (vector? value) (boolean (seq value)) (every? filled-text? value)))

(defn- expanded-path?
  "Tell whether a value is an absolute path with no placeholder left in it."
  [value]
  (and (filled-text? value) (str/starts-with? value "/") (not (str/includes? value "${"))))

(defn- time-zone?
  "Tell whether a value names a time zone, such as Europe/Lisbon."
  [value]
  (and (filled-text? value)
       (try
         (boolean (ZoneId/of value))
         (catch DateTimeException _ false))))

(defn- country?
  "Tell whether a value is a two-letter country code in capitals."
  [value]
  (and (string? value) (boolean (re-matches #"[A-Z]{2}" value))))

(defn- countries?
  "Tell whether a value lists at least one country."
  [value]
  (and (vector? value) (boolean (seq value)) (every? country? value)))

(defn- site-names?
  "Tell whether a value lists plain host names, without protocol, path or wildcard."
  [value]
  (and (vector? value)
       (every? #(and (string? %) (re-matches #"(?i)[a-z0-9-]+(\.[a-z0-9-]+)*" %)) value)))

(defn- hours-by-site?
  "Tell whether a value gives plain host names a whole number of hours each."
  [value]
  (and (map? value) (site-names? (vec (keys value))) (every? nat-int? (vals value))))

(defn- prices-by-site?
  "Tell whether a value gives plain host names a price in credits each."
  [value]
  (and (map? value) (site-names? (vec (keys value))) (every? pos-int? (vals value))))

(defn- tool-names?
  "Tell whether a value lists providers, tools or kinds of tools, such as */people."
  [value]
  (and (vector? value)
       (every? #(and (string? %) (re-matches #"(?:\*|[\w.-]+)(?:/[\w.-]+)*" %)) value)))

(def ^:private rules
  "Each setting the commands need, with what makes it usable."
  [[[:api-url] key-safe-url?]
   [[:api-key-command] command-line?]
   [[:timeout-ms] pos-int?]
   [[:max-wait-ms] nat-int?]
   [[:concurrency :max] #(or (= :auto %) (pos-int? %))]
   [[:concurrency :leave-free] nat-int?]
   [[:concurrency :max-wait-ms] nat-int?]
   [[:budget :max-credits-per-month] #(or (nil? %) (nat-int? %))]
   [[:budget :credit-floor] #(or (nil? %) (nat-int? %))]
   [[:budget :timezone] time-zone?]
   [[:budget :ledger] expanded-path?]
   [[:region :read] countries?]
   [[:region :search] country?]
   [[:search :limit] #(and (int? %) (<= 1 % 100))]
   [[:search :max-characters] #(and (int? %) (<= 100 % 20000))]
   [[:page :max-pages] #(and (int? %) (<= 1 % 1000))]
   [[:page :inline-characters] #(and (int? %) (<= 100 %))]
   [[:ask :max-characters] #(and (int? %) (<= 100 % 20000))]
   [[:alexandria :mode] #{:off :free :paid}]
   [[:alexandria :max-suggestions] nat-int?]
   [[:alexandria :max-credits-per-call] nat-int?]
   [[:alexandria :deny] tool-names?]
   [[:manual :max-credits] nat-int?]
   [[:manual :max-wait-ms] pos-int?]
   [[:cache :enabled] boolean?]
   [[:cache :dir] expanded-path?]
   [[:cache :min-bytes] nat-int?]
   [[:cache :max-entry-bytes] pos-int?]
   [[:cache :max-total-bytes] pos-int?]
   [[:cache :ttl-hours :page] nat-int?]
   [[:cache :ttl-hours :search] nat-int?]
   [[:cache :ttl-hours :manual] nat-int?]
   [[:cache :ttl-hours :tool] nat-int?]
   [[:cache :host-ttl-hours] hours-by-site?]
   [[:cache :keep-expired-hours] nat-int?]
   [[:cache :stale-if-error] boolean?]
   [[:costly-sites] prices-by-site?]
   [[:excluded-sites] site-names?]
   [[:allowed-sites] site-names?]])

(defn checked
  "Return usable settings, refusing with the name of the first setting that is not."
  [settings]
  (when-let [[setting] (first (remove (fn [[setting usable?]] (usable? (get-in settings setting))) rules))]
    (throw (ex-info "A setting is missing or unusable; set it in config.local.edn"
                    {:reason :invalid-setting :setting setting})))
  settings)
