(ns proton-pass.logic.managed-browser
  (:require [clojure.string :as str])
  (:import [java.nio ByteOrder]))

(defn published-browser
  "Read the loopback endpoint and browser path a complete DevToolsActivePort file holds."
  [port-file-text]
  (when-let [[_ port browser-path] (some->> port-file-text
                                            (re-matches #"(\d{1,5})\R(/devtools/browser/[\w-]+)\R?"))]
    {:endpoint (str "http://127.0.0.1:" port) :port (parse-long port) :browser-path browser-path}))

(defn- socket-address
  "The WebSocket address of a path on a browser's own endpoint."
  [{:keys [endpoint]} path]
  (str "ws" (subs endpoint (count "http")) path))

(defn same-browser?
  "Tell whether a /json/version answer comes from the browser that wrote the port file."
  [{:keys [browser-path] :as published} version]
  (= (:webSocketDebuggerUrl version) (socket-address published browser-path)))

(defn own-page?
  "Tell whether a listed page's DevTools socket is on the browser's own address and port."
  [published page]
  (str/starts-with? (str (:webSocketDebuggerUrl page)) (socket-address published "/devtools/page/")))

(def ^:private loopback-addresses
  "127.0.0.1 as /proc/net/tcp and, for a mapped socket, tcp6 write it per host byte order."
  {ByteOrder/LITTLE_ENDIAN #{"0100007F" "0000000000000000FFFF00000100007F"}
   ByteOrder/BIG_ENDIAN #{"7F000001" "00000000000000000000FFFF7F000001"}})

(def ^:private listening "0A")

(defn loopback-listener-ids
  "Select which users listen on a 127.0.0.1 port from the kernel's socket tables."
  [socket-tables byte-order port]
  (set (for [socket (str/split-lines socket-tables)
             :let [[_ address hex-port state user-id]
                   (re-find #"^\s*\d+: (\w+):(\w+) \S+ (\w+) \S+ \S+ \S+\s+(\d+)" socket)]
             :when (and (contains? (loopback-addresses byte-order) address)
                        (= listening state)
                        (= port (Long/parseLong hex-port 16)))]
         (parse-long user-id))))
