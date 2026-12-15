(ns nfe-archiver.download-flow-test
  (:require [clojure.java.io :as io]
            [nfe-archiver.plugin.download :as download]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [com.sun.net.httpserver HttpServer]
           [java.net InetSocketAddress]
           [java.nio.charset StandardCharsets]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- respond!
  "Serve one complete test response."
  [exchange content-type body]
  (let [bytes (.getBytes body StandardCharsets/UTF_8)]
    (.set (.getResponseHeaders exchange) "Content-Type" content-type)
    (.sendResponseHeaders exchange 200 (count bytes))
    (with-open [output (.getResponseBody exchange)]
      (.write output bytes))))

(defn- start-fixture-server!
  "Start a local server with an HTML-to-PDF invoice and a challenge page."
  []
  (let [server (HttpServer/create (InetSocketAddress. "127.0.0.1" 0) 0)
        port (.getPort (.getAddress server))
        base-url (str "http://127.0.0.1:" port)]
    (.createContext server "/contribuinte/notaprint.aspx"
                    (reify com.sun.net.httpserver.HttpHandler
                      (handle [_ exchange]
                        (respond! exchange "text/html"
                                  "<iframe src=\"notaprintpdf.aspx?ccm=1&amp;nf=2&amp;cod=SECRET#zoom=120\"></iframe>"))))
    (.createContext server "/contribuinte/notaprintpdf.aspx"
                    (reify com.sun.net.httpserver.HttpHandler
                      (handle [_ exchange]
                        (respond! exchange "application/pdf" "%PDF-1.7 fixture"))))
    (.createContext server "/plain-pdf"
                    (reify com.sun.net.httpserver.HttpHandler
                      (handle [_ exchange]
                        (respond! exchange "text/plain" "%PDF-1.7 plain"))))
    (.createContext server "/slow-body"
                    (reify com.sun.net.httpserver.HttpHandler
                      (handle [_ exchange]
                        (.set (.getResponseHeaders exchange) "Content-Type" "application/pdf")
                        (.sendResponseHeaders exchange 200 0)
                        (let [output (.getResponseBody exchange)]
                          (.write output (.getBytes "%PDF-1.7 slow"))
                          (.flush output)
                          (Thread/sleep 3000)
                          (.close output)))))
    (.createContext server "/challenge"
                    (reify com.sun.net.httpserver.HttpHandler
                      (handle [_ exchange]
                        (respond! exchange "text/html" "<p>Human verification required</p>"))))
    (.createContext server "/redirect-private"
                    (reify com.sun.net.httpserver.HttpHandler
                      (handle [_ exchange]
                        (.set (.getResponseHeaders exchange) "Location" (str base-url "/internal"))
                        (.sendResponseHeaders exchange 302 -1))))
    (.createContext server "/internal"
                    (reify com.sun.net.httpserver.HttpHandler
                      (handle [_ exchange]
                        (respond! exchange "application/pdf" "%PDF-1.7 internal"))))
    (.start server)
    {:server server :base-url base-url}))

(defflow downloader-follows-direct-links-and-refuses-challenges-flow
  {:init start-fixture-server!}
  (flow/flow "a direct invoice link becomes a local PDF"
             [base-url (flow/get-state :base-url)
              workspace (flow/invoke #(str (Files/createTempDirectory "nfe-download" (make-array FileAttribute 0))))
              destination (flow/return (str workspace "/health.pdf"))
              downloaded (flow/invoke #(download/download-pdf!
                                        (str base-url "/contribuinte/notaprint.aspx")
                                        destination
                                        {:allow-http? true :allow-private? true}))]
             (match? {:kind :pdf :path destination} downloaded)
             (match? "%PDF-1.7 fixture" (slurp destination))
             (flow/invoke #(io/delete-file destination)))
  (flow/flow "an unsupported page is reported without a downloaded file"
             [base-url (flow/get-state :base-url)
              workspace (flow/invoke #(str (Files/createTempDirectory "nfe-challenge" (make-array FileAttribute 0))))
              destination (flow/return (str workspace "/challenge.pdf"))
              refusal (flow/invoke #(try
                                      (download/download-pdf! (str base-url "/challenge") destination
                                                              {:allow-http? true :allow-private? true})
                                      (catch clojure.lang.ExceptionInfo exception
                                        (ex-data exception))))]
             (match? {:reason :unsupported-download} refusal)
             (match? false (.exists (io/file destination))))
  (flow/flow "a direct PDF served as text/plain remains valid bytes"
             [base-url (flow/get-state :base-url)
              workspace (flow/invoke #(str (Files/createTempDirectory "nfe-plain" (make-array FileAttribute 0))))
              destination (flow/return (str workspace "/plain.pdf"))
              downloaded (flow/invoke #(download/download-pdf!
                                        (str base-url "/plain-pdf")
                                        destination
                                        {:allow-http? true :allow-private? true}))]
             (match? {:kind :pdf :path destination} downloaded)
             (match? "%PDF-1.7 plain" (slurp destination)))
  (flow/flow "a redirect into a private address is refused"
             [base-url (flow/get-state :base-url)
              workspace (flow/invoke #(str (Files/createTempDirectory "nfe-private" (make-array FileAttribute 0))))
              destination (flow/return (str workspace "/private.pdf"))
              refusal (flow/invoke #(try
                                      (download/download-pdf! (str base-url "/redirect-private") destination
                                                              {:allow-http? true})
                                      (catch clojure.lang.ExceptionInfo exception
                                        (ex-data exception))))]
             (match? {:reason :private-address} refusal)
             (match? false (.exists (io/file destination))))
  (flow/flow "a stalled response body is cancelled at its read deadline"
             [base-url (flow/get-state :base-url)
              workspace (flow/invoke #(str (Files/createTempDirectory "nfe-timeout" (make-array FileAttribute 0))))
              destination (flow/return (str workspace "/slow.pdf"))
              refusal (flow/invoke #(try
                                      (download/download-pdf! (str base-url "/slow-body") destination
                                                              {:allow-http? true :allow-private? true
                                                               :read-timeout-ms 100})
                                      (catch clojure.lang.ExceptionInfo exception
                                        (ex-data exception))))]
             (match? {:reason :download-timeout} refusal)
             (match? false (.exists (io/file destination))))
  (flow/flow "the fixture server stops"
             [server (flow/get-state :server)]
             (flow/invoke #(.stop server 0))))
