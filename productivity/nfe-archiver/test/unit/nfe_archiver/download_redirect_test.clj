(ns nfe-archiver.download-redirect-test
  (:require [clojure.test :refer [deftest is]]
            [nfe-archiver.plugin.download :as download])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(deftest private-address-is-rejected-on-a-later-redirect-test
  (let [workspace (str (Files/createTempDirectory "nfe-redirect" (make-array FileAttribute 0)))
        requests (atom [])
        redirect {:status 302
                  :url "https://example.com/start"
                  :location "https://127.0.0.1/internal"
                  :content-type "text/plain"
                  :body (byte-array 0)}
        refusal (try
                  (download/download-pdf!
                   "https://example.com/start" (str workspace "/private.pdf")
                   {:resolve-addresses! (fn [host]
                                          (if (= "example.com" host)
                                            [(java.net.InetAddress/getByName "93.184.216.34")]
                                            [(java.net.InetAddress/getByName host)]))
                    :request! (fn [uri addresses]
                                (swap! requests conj {:url (str uri)
                                                      :addresses (map #(.getHostAddress %) addresses)})
                                redirect)})
                  (catch clojure.lang.ExceptionInfo exception
                    (ex-data exception)))]
    (is (= {:reason :private-address} refusal))
    (is (= [{:url "https://example.com/start" :addresses ["93.184.216.34"]}]
           (map #(update % :addresses vec) @requests)))))
