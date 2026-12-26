(ns shopping-protocol.logic.site
  (:require [clojure.string :as str]
            [shopping-protocol.logic.letter-case :as letter-case])
  (:import [java.net URI URISyntaxException]))

(defn- canonical-host
  "Lower-case a host name and drop trailing dots."
  [host]
  (some-> host letter-case/lower (str/replace #"\.+$" "")))

(defn- page-address
  "Scheme, host and port of a URL, or nil when it has no host."
  [url]
  (try
    (let [uri (URI. (str url))]
      (when (seq (.getHost uri))
        {:scheme (some-> (.getScheme uri) letter-case/lower)
         :host (canonical-host (.getHost uri))
         :port (.getPort uri)}))
    (catch URISyntaxException _ nil)))

(defn- same-site?
  "True when host is the allowlisted site or one of its subdomains."
  [host entry]
  (or (= host entry) (str/ends-with? host (str "." entry))))

(defn allowlist-entry
  "The most specific allowlist entry that covers host, or nil."
  [allowlist host]
  (let [host (canonical-host host)]
    (->> allowlist
         (map canonical-host)
         (remove str/blank?)
         (filter #(same-site? host %))
         (sort-by count >)
         first)))

(defn purchase-verdict
  "Whether a page may be bought on: HTTPS, default port and an allowlisted host."
  [allowlist url]
  (let [{:keys [scheme host port] :as address} (page-address url)
        entry (when address (allowlist-entry allowlist host))]
    (cond
      (nil? address) {:allowed? false :reason :malformed-url}
      (not= "https" scheme) {:allowed? false :reason :not-https :host host}
      (not (#{-1 443} port)) {:allowed? false :reason :unexpected-port :host host}
      (nil? entry) {:allowed? false :reason :not-on-allowlist :host host}
      :else {:allowed? true :host host :allowlist-entry entry})))

(defn page-origin-problem
  "Why a card-field page origin does not belong to the card-field site, or nil when it does."
  [allowlist card-site origin]
  (let [{:keys [allowed?] entry :allowlist-entry} (purchase-verdict allowlist origin)]
    (cond
      (not allowed?) :page-origin-not-allowlisted
      (not= entry (allowlist-entry allowlist card-site)) :page-origin-not-this-site)))

(defn approved-page-problem
  "Why a review page may not take the approved order's final click, or nil when it may."
  [allowlist page-url approved-site]
  (let [{:keys [allowed?] entry :allowlist-entry} (purchase-verdict allowlist page-url)]
    (cond
      (not allowed?) :site-not-allowed
      (not (and (string? approved-site) (= entry (allowlist-entry allowlist approved-site)))) :site-not-approved)))

(defn https-origin?
  "True for an https origin: a host on the default port, no user, path, query or fragment."
  [origin]
  (try
    (let [uri (URI. origin)]
      (boolean (and (= "https" (some-> (.getScheme uri) letter-case/lower)) (seq (.getHost uri))
                    (#{-1 443} (.getPort uri)) (nil? (.getRawUserInfo uri)) (empty? (.getRawPath uri))
                    (nil? (.getRawQuery uri)) (nil? (.getRawFragment uri)))))
    (catch Exception _ false)))
