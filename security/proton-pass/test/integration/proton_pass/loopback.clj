(ns proton-pass.loopback
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [com.sun.net.httpserver HttpHandler HttpServer]
           [java.io IOException]
           [java.net InetAddress InetSocketAddress ServerSocket Socket SocketTimeoutException]))

(defn answering-server!
  "Answer every path on a free loopback port with the text built from port and path."
  [answer]
  (let [server (HttpServer/create (InetSocketAddress. (InetAddress/getLoopbackAddress) 0) 0)
        port (.getPort (.getAddress server))]
    (.createContext server "/"
                    (reify HttpHandler
                      (handle [_ exchange]
                        (let [body (.getBytes ^String (answer port (.getPath (.getRequestURI exchange))) "UTF-8")]
                          (.sendResponseHeaders exchange 200 (alength body))
                          (with-open [response (.getResponseBody exchange)]
                            (.write response body))))))
    (.start server)
    {:port port :stop! #(.stop server 0)}))

(defn- request-head!
  "Read one HTTP request up to its empty line."
  [^Socket connection]
  (let [request (.getInputStream connection)
        head (StringBuilder.)]
    (loop []
      (let [next-byte (.read request)]
        (when-not (neg? next-byte)
          (.append head (char next-byte))
          (when-not (str/ends-with? head "\r\n\r\n")
            (recur)))))
    (str head)))

(defn relaying-server!
  "Answer the paths answer knows on a free loopback port and relay the rest to a target port."
  [answer target-port]
  (let [listener (ServerSocket. 0 50 (InetAddress/getLoopbackAddress))
        port (.getLocalPort listener)
        connections (atom [])
        serve! (fn [^Socket connection]
                 (let [head (request-head! connection)]
                   (if-let [body (answer port (second (str/split head #" ")))]
                     (with-open [response (.getOutputStream connection)]
                       (.write response (.getBytes (str "HTTP/1.1 200 OK\r\nContent-Length: "
                                                        (alength (.getBytes ^String body "UTF-8"))
                                                        "\r\nConnection: close\r\n\r\n" body)
                                                   "UTF-8")))
                     (let [target (Socket. (InetAddress/getLoopbackAddress) (int target-port))]
                       (swap! connections conj target)
                       (.write (.getOutputStream target) (.getBytes head))
                       (future (io/copy (.getInputStream target) (.getOutputStream connection)))
                       (io/copy (.getInputStream connection) (.getOutputStream target))))))]
    (future (try
              (loop []
                (let [connection (.accept listener)]
                  (swap! connections conj connection)
                  (future (serve! connection))
                  (recur)))
              (catch IOException _ :stopped)))
    {:port port
     :stop! (fn []
              (.close listener)
              (run! #(.close ^Socket %) @connections))}))

(defn- released?!
  "Tell whether the client closes a connection within five seconds."
  [^Socket connection]
  (try
    (.setSoTimeout connection 5000)
    (let [request (.getInputStream connection)]
      (loop []
        (or (neg? (.read request)) (recur))))
    (catch SocketTimeoutException _ false)
    (catch IOException _ true)))

(def ^:private probe-prefix "GET / ")

(def ^:private probe-prefix-length (count probe-prefix))

(defn- port-probe?
  "Tell whether a connection sends too little to be a request, or asks for the root page, as port scanners do."
  [first-bytes]
  (or (< (count first-bytes) probe-prefix-length) (str/starts-with? first-bytes probe-prefix)))

(defn- first-bytes!
  "Read enough of what a connection sends first to tell a probe; less when it stops within two seconds."
  [^Socket connection]
  (let [request (.getInputStream connection)
        sent (StringBuilder.)]
    (try
      (.setSoTimeout connection 2000)
      (loop []
        (let [next-byte (.read request)]
          (when-not (neg? next-byte)
            (.append sent (char next-byte))
            (when (< (.length sent) probe-prefix-length)
              (recur)))))
      (catch IOException _ nil))
    (str sent)))

(defn stalled-server!
  "Start an answer to the first connection that is no port probe, never finish it, and watch for its release."
  []
  (let [listener (ServerSocket. 0 50 (InetAddress/getLoopbackAddress))
        released (promise)]
    (future (try
              (loop []
                (let [connection (.accept listener)]
                  (if (port-probe? (first-bytes! connection))
                    (do (.close connection) (recur))
                    (with-open [connection connection]
                      (doto (.getOutputStream connection)
                        (.write (.getBytes "HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\n{"))
                        (.flush))
                      (deliver released (released?! connection))))))
              (catch IOException _ (deliver released :never-asked))))
    {:port (.getLocalPort listener)
     :released released
     :stop! #(.close listener)}))

(defn dial-counting-server!
  "Count the connections to a free loopback port that are not port probes, answering none of them."
  []
  (let [listener (ServerSocket. 0 50 (InetAddress/getLoopbackAddress))
        dials (atom 0)]
    (future (try
              (loop []
                (let [connection (.accept listener)]
                  (future (with-open [connection connection]
                            (when-not (port-probe? (first-bytes! connection))
                              (swap! dials inc))))
                  (recur)))
              (catch IOException _ :stopped)))
    {:port (.getLocalPort listener) :dials dials :stop! #(.close listener)}))

(defn unused-port!
  "Return a loopback port that nothing listens on."
  []
  (with-open [listener (ServerSocket. 0 50 (InetAddress/getLoopbackAddress))]
    (.getLocalPort listener)))

(defn browser-socket!
  "Read the address of the DevTools socket a loopback browser offers for itself."
  [endpoint]
  (:webSocketDebuggerUrl (json/read-str (slurp (str endpoint "/json/version")) :key-fn keyword)))
