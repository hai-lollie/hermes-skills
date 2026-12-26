(ns proton-pass.logic.access
  (:require [clojure.string :as str])
  (:import [java.net URI]))

(defn field-request
  "Build pass-cli arguments that read one field of a vault item."
  [{:keys [vault item field]}]
  ["item" "view" "--vault-name" vault "--item-title" item "--field" field])

(defn field-missing?
  "Tell whether a pass-cli outcome is its refusal for an empty or absent item field."
  [{:keys [exit err]}]
  (and (= 1 exit) (str/starts-with? (str err) "Error: Field does not exist")))

(defn one-time-code-request
  "Build pass-cli arguments that generate an item's current one-time codes as JSON."
  [{:keys [vault item]}]
  ["item" "totp" "--vault-name" vault "--item-title" item "--output" "json"])

(defn one-time-code
  "Select the login's own one-time code from pass-cli's JSON code map."
  [codes]
  (get codes "totp_uri"))

(defn item-request
  "Build pass-cli arguments that view one vault item as JSON."
  [{:keys [vault item]}]
  ["item" "view" "--vault-name" vault "--item-title" item "--output" "json"])

(defn login-urls
  "Select only the website URLs from pass-cli's JSON view of a login item."
  [item-view]
  (vec (get-in item-view ["item" "content" "content" "Login" "urls"])))

(defn vault-names
  "Select only the vault names from pass-cli's JSON vault list."
  [vault-list]
  (mapv #(get % "name") (get vault-list "vaults")))

(defn item-summaries
  "Select only item titles and types from pass-cli's JSON item list."
  [item-list]
  (mapv (fn [item] {:title (get item "title") :type (get item "item_type")}) (get item-list "items")))

(defn access-reason
  "Return a trimmed audit reason, refusing blank or over-long explanations."
  [reason max-length]
  (let [trimmed (some-> reason str/trim)]
    (cond
      (str/blank? trimmed)
      (throw (ex-info "An access reason is required" {:reason :missing-access-reason}))
      (> (count trimmed) max-length)
      (throw (ex-info "The access reason is too long" {:reason :access-reason-too-long
                                                       :max-length max-length}))
      :else trimmed)))

(def ^:private default-ports {"http" 80 "https" 443})

(defn- origin
  "Return the scheme, host and port of an absolute URL string with default ports implicit."
  [url]
  (when (string? url)
    (try
      (let [uri (URI. url)
            scheme (some-> (.getScheme uri) str/lower-case)
            port (.getPort uri)]
        (when (and scheme (.getHost uri))
          [scheme (str/lower-case (.getHost uri)) (if (= port (default-ports scheme)) -1 port)]))
      (catch java.net.URISyntaxException _ nil))))

(defn origin-allowed?
  "Tell whether a page URL shares an exact origin with one of the allowed URLs."
  [allowed-urls page-url]
  (let [page-origin (origin page-url)]
    (boolean (and page-origin (some #{page-origin} (keep origin allowed-urls))))))

(defn- origin-text
  "Render an origin as scheme, host and port, leaving a default port out."
  [[scheme host port]]
  (str scheme "://" host (when (pos? port) (str ":" port))))

(defn origin-label
  "Render a URL's origin with a default port left out, or nil when the URL has no origin."
  [url]
  (some-> (origin url) origin-text))

(def ^:private site-name
  "A lower-case host of two or more DNS labels that ends in a name, so never an IP address."
  #"(?:[a-z0-9-]+\.)+[a-z][a-z0-9-]*")

(def ^:private longest-dns-name
  "The most characters a DNS host name can have."
  253)

(defn- www-variant
  "Return an https origin with its leading www. label removed, or added when it has none."
  [[scheme host port]]
  (let [port-a-browser-can-be-on? (or (= -1 port) (<= 1 port 65535))]
    (when (and (= "https" scheme) port-a-browser-can-be-on? (<= (count host) longest-dns-name))
      (let [[_ www site] (re-matches #"(www\.)?(.*)" host)
            variant-host (if www site (str "www." site))]
        (when (and (re-matches site-name site) (<= (count variant-host) longest-dns-name))
          [scheme variant-host port])))))

(defn- well-formed-origin-rules?
  "Tell whether origin rules are a map whose :www-variant, when present, is a boolean."
  [rules]
  (and (map? rules) (or (not (contains? rules :www-variant)) (boolean? (:www-variant rules)))))

(defn origin-rules
  "Return the origin rules a settings or request map carries, refusing a malformed value."
  [holder]
  (when (contains? holder :origin-rules)
    (let [rules (:origin-rules holder)]
      (when-not (well-formed-origin-rules? rules)
        (throw (ex-info (str "The :origin-rules setting is invalid: "
                             "set its :www-variant to true or false in config.local.edn")
                        {:reason :invalid-setting :setting :origin-rules})))
      rules)))

(defn sign-in-origins
  "List a login item's URLs plus, when the origin rules say so, their www variants."
  [origin-rules item-urls]
  (if (true? (:www-variant origin-rules))
    (into (vec item-urls) (comp (keep origin) (keep www-variant) (map origin-text)) item-urls)
    item-urls))
