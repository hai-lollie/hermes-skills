(ns proton-pass.loopback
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

(defn stalled-server!
  "Start one answer on a free loopback port, never finish it, and watch for its release."
  []
  (let [listener (ServerSocket. 0 50 (InetAddress/getLoopbackAddress))
        released (future (try
                           (with-open [connection (.accept listener)]
                             (doto (.getOutputStream connection)
                               (.write (.getBytes "HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\n{"))
                               (.flush))
                             (released?! connection))
                           (catch IOException _ :never-asked)))]
    {:port (.getLocalPort listener)
     :released released
     :stop! #(.close listener)}))

(defn unused-port!
  "Return a loopback port that nothing listens on."
  []
  (with-open [listener (ServerSocket. 0 50 (InetAddress/getLoopbackAddress))]
    (.getLocalPort listener)))
