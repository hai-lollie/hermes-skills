(ns nfe-archiver.download-redirect-test
  (:require [clojure.test :refer [deftest is]]
            [nfe-archiver.plugin.download :as download])
  (:import [java.io ByteArrayInputStream]
           [java.net URI]
           [java.net.http HttpHeaders HttpResponse]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.util Optional]
           [java.util.function BiPredicate]))

(deftest private-address-is-rejected-on-a-later-redirect-test
  (let [workspace (str (Files/createTempDirectory "nfe-redirect" (make-array FileAttribute 0)))
        requests (atom [])
        redirect (reify HttpResponse
                   (statusCode [_] 302)
                   (request [_] nil)
                   (previousResponse [_] (Optional/empty))
                   (headers [_]
                     (HttpHeaders/of {"location" ["https://127.0.0.1/internal"]}
                                     (reify BiPredicate (test [_ _key _value] true))))
                   (body [_] (ByteArrayInputStream. (byte-array 0)))
                   (sslSession [_] (Optional/empty))
                   (uri [_] (URI. "https://example.com/start"))
                   (version [_] nil))
        refusal (try
                  (download/download-pdf! "https://example.com/start" (str workspace "/private.pdf")
                                          {:resolve-addresses! (fn [host]
                                                                 (if (= "example.com" host)
                                                                   [(java.net.InetAddress/getByName "93.184.216.34")]
                                                                   [(java.net.InetAddress/getByName host)]))
                                           :request! (fn [_client request]
                                                       (swap! requests conj (str (.uri request)))
                                                       redirect)})
                  (catch clojure.lang.ExceptionInfo exception
                    (ex-data exception)))]
    (is (= {:reason :private-address} refusal))
    (is (= ["https://example.com/start"] @requests))))
