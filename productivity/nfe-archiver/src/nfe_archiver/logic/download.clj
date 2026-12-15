(ns nfe-archiver.logic.download
  (:require [clojure.string :as str])
  (:import [java.net URI]))

(defn private-address?
  "Recognize local, private and unique-local download destinations."
  [address]
  (let [octets (.getAddress address)
        unique-local-v6? (and (= 16 (alength octets))
                              (= 0xfc (bit-and 0xfe (bit-and 0xff (aget octets 0)))))]
    (or unique-local-v6?
        (.isAnyLocalAddress address)
        (.isLoopbackAddress address)
        (.isLinkLocalAddress address)
        (.isSiteLocalAddress address)
        (.isMulticastAddress address))))

(defn- iframe-pdf-link
  "Find the fiscal PDF iframe in an HTML response."
  [body]
  (second (re-find #"(?i)src=[\"']([^\"']*notaprintpdf[^\"']*)[\"']" body)))

(defn document-response
  "Classify one HTTP response and discover any embedded PDF link."
  [{:keys [url content-type body]}]
  (let [html-body (if (and (bytes? body) (str/includes? (or content-type "") "text/html"))
                    (String. body java.nio.charset.StandardCharsets/UTF_8)
                    body)]
    (if (and (bytes? body)
             (<= 5 (count body))
             (= "%PDF-" (String. body 0 5 java.nio.charset.StandardCharsets/UTF_8)))
      {:kind :pdf :bytes body}
      (if-let [pdf-link (when (str/includes? (or content-type "") "text/html")
                          (iframe-pdf-link html-body))]
        (let [decoded-link (-> pdf-link
                               (str/replace "&amp;" "&")
                               (str/replace #"#.*$" ""))]
          {:kind :pdf-link :url (str (.resolve (URI. url) decoded-link))})
        {:kind :unsupported}))))
