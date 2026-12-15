(ns nfe-archiver.proxy-flow-test
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is]])
  (:import [com.sun.net.httpserver HttpServer]
           [java.net InetSocketAddress]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.util.concurrent TimeUnit]))

(deftest pinned-download-does-not-inherit-ambient-proxy-test
  (let [proxy-requests (atom 0)
        proxy (HttpServer/create (InetSocketAddress. "127.0.0.1" 0) 0)
        workspace (str (Files/createTempDirectory "nfe-proxy" (make-array FileAttribute 0)))
        proxy-url (str "http://127.0.0.1:" (.getPort (.getAddress proxy)))]
    (.createContext proxy "/"
                    (reify com.sun.net.httpserver.HttpHandler
                      (handle [_ exchange]
                        (swap! proxy-requests inc)
                        (let [bytes (.getBytes "%PDF-1.7 proxy")]
                          (.set (.getResponseHeaders exchange) "Content-Type" "application/pdf")
                          (.sendResponseHeaders exchange 200 (count bytes))
                          (with-open [output (.getResponseBody exchange)]
                            (.write output bytes))))))
    (.start proxy)
    (try
      (let [expression (str "(require '[nfe-archiver.plugin.download :as download])"
                            "(try (download/download-pdf! "
                            "\"http://example.com/start\" \"" workspace "/proxy.pdf\" "
                            "{:allow-http? true :read-timeout-ms 100}) "
                            "(catch Exception _ (System/exit 2)))")
            builder (ProcessBuilder. ["clojure" "-M" "-e" expression])]
        (.directory builder (io/file "."))
        (.put (.environment builder) "http_proxy" proxy-url)
        (.put (.environment builder) "https_proxy" proxy-url)
        (.put (.environment builder) "no_proxy" "")
        (.redirectOutput builder java.lang.ProcessBuilder$Redirect/DISCARD)
        (.redirectError builder java.lang.ProcessBuilder$Redirect/DISCARD)
        (let [process (.start builder)]
          (is (true? (.waitFor process 30 TimeUnit/SECONDS)))
          (is (not= 0 (.exitValue process)))
          (is (= 0 @proxy-requests))))
      (finally (.stop proxy 0)))))
