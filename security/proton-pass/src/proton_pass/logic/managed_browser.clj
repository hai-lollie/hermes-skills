(ns proton-pass.logic.managed-browser
  (:require [clojure.string :as str]))

(defn published-browser
  "Read the loopback endpoint and browser path a complete DevToolsActivePort file holds."
  [port-file-text]
  (when-let [[_ port browser-path] (some->> port-file-text
                                            (re-matches #"(\d{1,5})\R(/devtools/browser/[\w-]+)\R?"))]
    {:endpoint (str "http://127.0.0.1:" port) :port (parse-long port) :browser-path browser-path}))

(defn same-browser?
  "Tell whether a /json/version answer comes from the browser that wrote the port file."
  [{:keys [endpoint browser-path]} version]
  (= (:webSocketDebuggerUrl version)
     (str "ws" (subs endpoint (count "http")) browser-path)))

(def ^:private loopback-addresses
  "127.0.0.1 as /proc/net/tcp writes it, and as /proc/net/tcp6 does for a mapped socket."
  #{"0100007F" "0000000000000000FFFF00000100007F"})

(def ^:private listening "0A")

(defn loopback-listener-ids
  "Select which users listen on a 127.0.0.1 port from the kernel's socket tables."
  [socket-tables port]
  (set (for [socket (str/split-lines socket-tables)
             :let [[_ address hex-port state user-id]
                   (re-find #"^\s*\d+: (\w+):(\w+) \S+ (\w+) \S+ \S+ \S+\s+(\d+)" socket)]
             :when (and (loopback-addresses address) (= listening state) (= port (Long/parseLong hex-port 16)))]
         (parse-long user-id))))
