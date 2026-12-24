(ns nfe-archiver.proxy-flow-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [nfe-archiver.workspace :as workspace])
  (:import [com.sun.net.httpserver HttpServer]
           [java.net InetSocketAddress]
           [java.util.concurrent TimeUnit]))

(deftest pinned-download-does-not-inherit-ambient-proxy-test
  (let [proxy-requests (atom 0)
        proxy (HttpServer/create (InetSocketAddress. "127.0.0.1" 0) 0)
        workspace (workspace/workspace! "nfe-proxy")
        proxy-url (str "http://127.0.0.1:" (.getPort (.getAddress proxy)))]
    (.createContext proxy "/"
                    (reify com.sun.net.httpserver.HttpHandler
                      (handle [_ exchange]
                        (when (.isAbsolute (.getRequestURI exchange)) ; only proxied requests, not local port probes
                          (swap! proxy-requests inc))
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
                            "(catch Exception exception "
                            "(println (pr-str (ex-data exception))) (System/exit 2)))")
            builder (ProcessBuilder. ["clojure" "-M" "-e" expression])]
        (.directory builder (io/file "."))
        (.put (.environment builder) "http_proxy" proxy-url)
        (.put (.environment builder) "https_proxy" proxy-url)
        (.put (.environment builder) "no_proxy" "")
        (.redirectErrorStream builder true)
        (let [process (.start builder)
              completed (.waitFor process 30 TimeUnit/SECONDS)]
          (when-not completed (.destroyForcibly process))
          (let [output (slurp (.getInputStream process))]
            (is (true? completed))
            (is (not= 0 (.exitValue process)))
            (is (not= "nil" (str/trim output)))
            (is (not (str/includes? output "invalid-download-url")))
            (is (= 0 @proxy-requests)))))
      (finally (.stop proxy 0)))))
