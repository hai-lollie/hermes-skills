(ns firecrawl-web.logic.site
  (:require [clojure.string :as str]
            [firecrawl-web.logic.text :as text])
  (:import [java.net InetAddress URI URISyntaxException URLDecoder]))

(def ^:private networks
  "Address blocks that never leave this machine, the first match naming the group."
  [[:vpn "100.64.0.0" 10] ; public-scan: allow
   [:vpn "fd7a:115c:a1e0::" 48]
   [:this-machine "127.0.0.0" 8]
   [:this-machine "0.0.0.0" 8]
   [:this-machine "::" 96]
   [:local-network "10.0.0.0" 8] ; public-scan: allow
   [:local-network "172.16.0.0" 12] ; public-scan: allow
   [:local-network "192.168.0.0" 16] ; public-scan: allow
   [:local-network "169.254.0.0" 16] ; public-scan: allow
   [:local-network "fc00::" 7]
   [:local-network "fe80::" 10]
   [:unclear-address "::" 3]
   [:unclear-address "2002::" 16]])

(def ^:private private-names
  "Name endings only this machine, its network or its VPN can answer for."
  [[:this-machine "localhost"]
   [:local-name "local"]
   [:local-name "lan"]
   [:local-name "internal"]
   [:local-name "home.arpa"]
   [:vpn "ts.net"]])

(def ^:private longest-address
  "More characters than any page needs; a longer address is not looked into."
  8000)

(defn site-name?
  "Tell whether a text is a full host name, such as docs.example.org."
  [text]
  (let [labels (str/split text #"\." -1)]
    (and (<= (count text) 253)
         (< 1 (count labels))
         (every? #(re-matches #"[A-Za-z0-9-]+" %) labels))))

(defn- web-uri
  "An http or https address taken apart; nil when it is not one or names no host."
  [address]
  (try
    (let [uri (URI. (if (<= (count address) longest-address) (str address) ""))
          scheme (some-> (.getScheme uri) text/lower)]
      (when (and (contains? #{"http" "https"} scheme) (.getHost uri))
        uri))
    (catch URISyntaxException _ nil)))

(defn- host-of
  "The lower-case host of a web address, without a final dot."
  [uri]
  (-> (.getHost ^URI uri) text/lower (str/replace #"\.$" "")))

(defn host
  "The host of a web address, in lower case; nil when it names none."
  [address]
  (some-> (web-uri address) host-of))

(defn under?
  "Tell whether an address is another one or lies below it on the same site."
  [base address]
  (let [place (fn [^URI uri] [(text/lower (.getScheme uri)) (host-of uri) (.getPort uri)])
        folder (fn [^URI uri] (str (str/replace (str (.getRawPath uri)) #"/+$" "") "/"))
        base-uri (web-uri base)
        uri (web-uri address)]
    (boolean (and base-uri uri
                  (= (place base-uri) (place uri))
                  (str/starts-with? (folder uri) (folder base-uri))))))

(def ^:private secret-name
  "Parameter names whose value usually opens something."
  (re-pattern (str "(?i)(?:.*(?:token|secret|password|passwd|pwd|signature|credentials?|jwt|sess(?:ion)?(?:_?id)?|"
                   "(?:api|access|private)[_.-]?key)|sig|key|auth)")))

(defn- carries-secret?
  "Tell whether an address holds a sign-in name, or a parameter named like a secret."
  [uri]
  (boolean (or (.getRawUserInfo ^URI uri)
               (some (fn [parameter]
                       (let [[named value] (str/split parameter #"=" 2)]
                         (and (not (str/blank? value))
                              (re-matches secret-name (URLDecoder/decode named "UTF-8")))))
                     (mapcat #(str/split (str %) #"[&;?]") [(.getRawQuery ^URI uri) (.getRawFragment ^URI uri)])))))

(defn- plain-ipv4?
  "Tell whether a host is four plain decimal numbers; a URI holds none above 255."
  [host]
  (boolean (re-matches #"(?:(?:0|[1-9]\d*)\.){3}(?:0|[1-9]\d*)" host)))

(defn- ip-bytes
  "The bytes of an IP address written as a number, without its network card; nil for a name."
  [host]
  (when (or (plain-ipv4? host) (str/starts-with? host "["))
    (.getAddress (InetAddress/getByName (str/replace host #"%[^\]]*" "")))))

(defn- plain-number
  "The usual way to write an IP address, whatever way it was written in."
  [address-bytes]
  (.getHostAddress (InetAddress/getByAddress address-bytes)))

(defn- block-number
  "The leading bits of an address as one number."
  [address-bytes bits]
  (.shiftRight (BigInteger. 1 ^bytes address-bytes) (- (* 8 (count address-bytes)) bits)))

(defn- within?
  "Tell whether an address belongs to a network of the same family."
  [address-bytes [_ network bits]]
  (let [network-bytes (.getAddress (InetAddress/getByName network))]
    (and (= (count network-bytes) (count address-bytes))
         (= (block-number network-bytes bits) (block-number address-bytes bits)))))

(defn network-exclusion
  "Why an IP address must not be sent to the provider, or nil when it is public."
  [address-bytes]
  (some #(when (within? address-bytes %) (first %)) networks))

(defn of-site?
  "Tell whether a host is a site or one of its subdomains."
  [host site]
  (let [site (text/lower site)]
    (or (= host site) (str/ends-with? host (str "." site)))))

(defn- odd-number?
  "Tell whether a host ends like a number, which some programs read as an IP address."
  [host]
  (boolean (re-find #"(?:^|\.)(?:\d+|0x[0-9a-f]*)$" host)))

(defn- configured?
  "Tell whether a host belongs to an excluded site and to none of the allowed ones."
  [{:keys [excluded-sites allowed-sites]} host]
  (boolean (and (some #(of-site? host %) excluded-sites)
                (not-any? #(of-site? host %) allowed-sites))))

(defn- name-exclusion
  "Why a host name must not leave this machine whatever is configured, or nil."
  [host]
  (or (some (fn [[group ending]] (when (of-site? host ending) group)) private-names)
      (when-not (str/includes? host ".") :local-name)))

(defn exclusion
  "Why an address must not be sent to the provider, or nil when it may be."
  [site-rules address]
  (if-let [uri (web-uri address)]
    (let [host (host-of uri)
          address-bytes (ip-bytes host)]
      (cond
        (carries-secret? uri) :carries-secret
        (and (nil? address-bytes) (odd-number? host)) :unclear-address
        :else (or (if address-bytes (network-exclusion address-bytes) (name-exclusion host))
                  (when (configured? site-rules (if address-bytes (plain-number address-bytes) host))
                    :configured-site))))
    :unclear-address))

(defn- without-end-punctuation
  "An address without the punctuation that ends the words around it."
  [address]
  (str/replace address #"(?<![])'*`.,;:!?])[])'*`.,;:!?]+$" ""))

(defn exclusion-among
  "Why words must not be sent to the provider, for a site or address they name; else nil."
  [site-rules text]
  (let [sites (map second (re-seq #"(?i)(?<!\S)site:([a-z0-9.-]+)" text))
        addresses (re-seq #"(?i)https?://[^\s<>\"]+" text)]
    (or (when (some #(some-> (web-uri %) carries-secret?) addresses)
          :carries-secret)
        (some #(exclusion site-rules %)
              (concat (map #(str "https://" % "/") (filter site-name? sites))
                      (map without-end-punctuation addresses))))))
