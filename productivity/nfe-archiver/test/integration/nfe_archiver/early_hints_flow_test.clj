(ns nfe-archiver.early-hints-flow-test
  (:require [clojure.test :refer [deftest is]]
            [nfe-archiver.plugin.download :as download])
  (:import [java.net ServerSocket]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(deftest early-hints-before-final-response-are-accepted-test
  (let [server (ServerSocket. 0)
        workspace (str (Files/createTempDirectory "nfe-early-hints" (make-array FileAttribute 0)))
        destination (str workspace "/invoice.pdf")
        body (.getBytes "%PDF-1.7 hints")
        responder (Thread.
                   (fn []
                     (with-open [socket (.accept server)]
                       (let [output (.getOutputStream socket)
                             headers (str "HTTP/1.1 103 Early Hints\r\n"
                                          "Link: </style.css>\r\n\r\n"
                                          "HTTP/1.1 200 OK\r\n"
                                          "Content-Type: application/pdf\r\n"
                                          "Content-Length: " (count body) "\r\n\r\n")]
                         (.write output (.getBytes headers))
                         (.write output body)
                         (.flush output)))))]
    (.start responder)
    (try
      (let [result (download/download-pdf!
                    (str "http://127.0.0.1:" (.getLocalPort server) "/invoice")
                    destination {:allow-http? true :allow-private? true})]
        (is (= destination (:path result)))
        (is (= (vec body) (vec (Files/readAllBytes (.toPath (java.io.File. destination)))))))
      (finally
        (.close server)
        (.join responder 5000)))))
