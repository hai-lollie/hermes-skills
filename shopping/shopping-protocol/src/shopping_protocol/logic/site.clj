(ns shopping-protocol.logic.site
  (:require [clojure.string :as str]
            [shopping-protocol.logic.public-suffix :as public-suffix])
  (:import [java.net URI URISyntaxException]))

(defn- canonical-host
  "Lower-case a host name and drop trailing dots."
  [host]
  (some-> host str/lower-case (str/replace #"\.+$" "")))

(defn- page-address
  "Scheme, host and port of a URL, or nil when it has no host."
  [url]
  (try
    (let [uri (URI. (str url))]
      (when (seq (.getHost uri))
        {:scheme (some-> (.getScheme uri) str/lower-case)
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

(defn- names-below
  "The host and each parent domain of it down to, but not including, the allowlist entry."
  [host entry]
  (take-while #(not= entry %) (iterate #(second (str/split % #"\." 2)) host)))

(defn purchase-verdict
  "Whether a page may be bought on: HTTPS, default port, allowlisted, no suffix in between."
  [allowlist suffixes url]
  (let [{:keys [scheme host port] :as address} (page-address url)
        entry (when address (allowlist-entry allowlist host))]
    (cond
      (nil? address) {:allowed? false :reason :malformed-url}
      (not= "https" scheme) {:allowed? false :reason :not-https :host host}
      (not (#{-1 443} port)) {:allowed? false :reason :unexpected-port :host host}
      (nil? entry) {:allowed? false :reason :not-on-allowlist :host host}
      (some #(public-suffix/public-suffix? suffixes %) (names-below host entry))
      {:allowed? false :reason :public-suffix-in-between :host host :allowlist-entry entry}
      :else {:allowed? true :host host :allowlist-entry entry})))
