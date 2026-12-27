(ns nfe-archiver.download-redirect-test
  (:require [clojure.test :refer [deftest is]]
            [nfe-archiver.plugin.download :as download]
            [nfe-archiver.workspace :as workspace])
  (:import [java.net InetAddress URI]
           [java.nio.charset StandardCharsets]))

(deftest private-address-is-rejected-on-a-later-redirect-test
  (let [workspace (workspace/workspace! "nfe-redirect")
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

(def ^:private page-url
  "Synthetic fiscal page URLs, numbered by the hop that reaches them."
  "https://nfe.example.invalid/notaprintpdf.aspx?n=")

(defn- public-address
  "Resolve every host to one documentation address, never a private one."
  [_host]
  [(InetAddress/getByName "192.0.2.10")])

(def ^:private pdf-page
  {:status 200 :content-type "application/pdf" :body (.getBytes "%PDF-1.7 hops" StandardCharsets/UTF_8)})

(defn- redirect-to [url]
  {:status 302 :location url :content-type "text/plain" :body (byte-array 0)})

(defn- framing [source]
  {:status 200 :content-type "text/html"
   :body (.getBytes (str "<iframe src=\"" source "\">") StandardCharsets/UTF_8)})

(defn- chain-download!
  "Download page 0 of a site where each of `hops` pages leads on by `step`, ending at a PDF."
  [hops step requests]
  (let [site (into {(str page-url hops) pdf-page}
                   (for [n (range hops)] [(str page-url n) (step (inc n))]))]
    (try
      (:kind (download/download-pdf!
              (str page-url 0) (str (workspace/workspace! "nfe-hops") "/invoice.pdf")
              {:resolve-addresses! public-address
               :request! (fn [uri _addresses]
                           (swap! requests conj (str uri))
                           (assoc (get site (str uri)) :url (str uri)))}))
      (catch clojure.lang.ExceptionInfo exception
        (:reason (ex-data exception))))))

(deftest two-http-redirects-are-followed-and-a-third-is-refused-test
  (let [redirect #(redirect-to (str page-url %))]
    (is (= :pdf (chain-download! 2 redirect (atom []))))
    (is (= :too-many-redirects (chain-download! 3 redirect (atom []))))))

(deftest two-iframe-hops-are-followed-and-a-third-is-refused-test
  (let [frame #(framing (str "notaprintpdf.aspx?n=" %))]
    (is (= :pdf (chain-download! 2 frame (atom []))))
    (is (= :too-many-redirects (chain-download! 3 frame (atom []))))))

(deftest plain-http-is-refused-unless-allowed-test
  (let [requests (atom [])
        refusal (try
                  (download/download-pdf! "http://nfe.example.invalid/invoice.pdf"
                                          (str (workspace/workspace! "nfe-http") "/invoice.pdf")
                                          {:resolve-addresses! public-address
                                           :request! (fn [uri _addresses]
                                                       (swap! requests conj (str uri))
                                                       (assoc pdf-page :url (str uri)))})
                  (catch clojure.lang.ExceptionInfo exception
                    (:reason (ex-data exception))))]
    (is (= :invalid-download-url refusal))
    (is (empty? @requests))))

(deftest curl-pins-the-default-or-given-port-test
  (let [pin (deref #'nfe-archiver.plugin.download/curl-resolve-rule)
        v4 (public-address "nfe.example.invalid")
        v6 [(InetAddress/getByName "2001:db8::1")]]
    (is (= "nfe.example.invalid:443:192.0.2.10" (pin (URI. "https://nfe.example.invalid/a") v4)))
    (is (= "nfe.example.invalid:80:192.0.2.10" (pin (URI. "http://nfe.example.invalid/a") v4)))
    (is (= "nfe.example.invalid:8443:[2001:db8:0:0:0:0:0:1]"
           (pin (URI. "https://nfe.example.invalid:8443/a") v6)))))
