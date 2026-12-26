(ns proton-pass.logic.remote-browser
  (:require [clojure.string :as str])
  (:import [java.net URI]))

(defn- socket-host
  "The lower-cased host of a wss address, or nil when the text is not such an address."
  [address]
  (try
    (let [uri (URI. address)]
      (when (and (.getHost uri) (= "wss" (some-> (.getScheme uri) str/lower-case)))
        (str/lower-case (.getHost uri))))
    (catch java.net.URISyntaxException _ nil)))

(defn- listed-hosts
  "The lower-cased hosts of a list or set of allowed hosts; none for any other value."
  [allowed-hosts]
  (when (or (sequential? allowed-hosts) (set? allowed-hosts))
    (set (map (comp str/lower-case str) allowed-hosts))))

(defn browser-address
  "Return a remote browser's wss address when its host is listed, refusing every other one."
  [allowed-hosts address-text]
  (let [address (str/trim (str address-text))
        host (socket-host address)]
    (when-not host
      (throw (ex-info "The remote browser address must be a wss:// address" {:reason :invalid-remote-browser})))
    (when-not (contains? (listed-hosts allowed-hosts) host)
      (throw (ex-info "The remote browser's host is not an allowed one"
                      {:reason :remote-browser-not-allowed :host host})))
    address))

(def address-file-limit
  "The most bytes an address file may hold; a wss address with its token is far shorter."
  4096)

(defn oversized?
  "Tell whether a byte count is more than an address file may hold."
  [byte-count]
  (> byte-count address-file-limit))

(def ^:private file-type-bits 0170000)

(def ^:private regular-file 0100000)

(def ^:private directory 0040000)

(def ^:private group-and-others-bits 077)

(def ^:private group-and-others-write-bits 022)

(defn private-file?
  "Tell whether attributes describe a regular file of this user that nobody else can reach."
  [{:keys [uid mode]} user-id]
  (and (= user-id uid)
       (= regular-file (bit-and mode file-type-bits))
       (zero? (bit-and mode group-and-others-bits))))

(defn private-directory?
  "Tell whether attributes describe a directory of this user that nobody else can write."
  [{:keys [uid mode]} user-id]
  (and (= user-id uid)
       (= directory (bit-and mode file-type-bits))
       (zero? (bit-and mode group-and-others-write-bits))))

(defn command-failure
  "Describe a failed DevTools command by method and numeric code, never the browser's words."
  [method error]
  (let [code (when (map? error) (:code error))]
    (cond-> {:reason :devtools-error :method method}
      (integer? code) (assoc :code code))))

(defn listed-targets
  "Shape the targets a browser reports like a DevTools listing, each with its :id."
  [targets-answer]
  (let [target-infos (when (map? targets-answer) (:targetInfos targets-answer))]
    (when-not (sequential? target-infos)
      (throw (ex-info "The browser did not list its targets" (command-failure "Target.getTargets" nil))))
    (into []
          (comp (filter #(and (map? %) (string? (:targetId %)) (not (str/blank? (:targetId %)))))
                (map #(assoc % :id (:targetId %))))
          target-infos)))

(defn attached-session
  "Return the session a browser names for an attached target, refusing an answer with none."
  [attach-answer]
  (let [session-id (when (map? attach-answer) (:sessionId attach-answer))]
    (when-not (and (string? session-id) (not (str/blank? session-id)))
      (throw (ex-info "The browser did not attach to the target" (command-failure "Target.attachToTarget" nil))))
    session-id))
