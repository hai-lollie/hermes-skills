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

(defn browser-address
  "Return a remote browser's wss address when its host is listed, refusing every other one."
  [allowed-hosts address-text]
  (let [address (str/trim (str address-text))
        host (socket-host address)]
    (when-not host
      (throw (ex-info "The remote browser address must be a wss:// address" {:reason :invalid-remote-browser})))
    (when-not (and (sequential? allowed-hosts) (some #{host} (map (comp str/lower-case str) allowed-hosts)))
      (throw (ex-info "The remote browser's host is not an allowed one"
                      {:reason :remote-browser-not-allowed :host host})))
    address))

(def ^:private file-type-bits 0170000)

(def ^:private regular-file 0100000)

(def ^:private group-and-others-bits 077)

(defn private-file?
  "Tell whether attributes describe a regular file of this user that nobody else can reach."
  [{:keys [uid mode]} user-id]
  (and (= user-id uid)
       (= regular-file (bit-and mode file-type-bits))
       (zero? (bit-and mode group-and-others-bits))))

(defn listed-targets
  "Shape the target infos a browser reports like a DevTools listing, each with its :id."
  [target-infos]
  (mapv #(assoc % :id (:targetId %)) target-infos))
