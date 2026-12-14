(ns nfe-archiver.logic.download
  (:require [clojure.string :as str])
  (:import [java.net URI]))

(defn- iframe-pdf-link
  "Find the fiscal PDF iframe in an HTML response."
  [body]
  (second (re-find #"(?i)<iframe[^>]+src=[\"']([^\"']*notaprintpdf[^\"']*)[\"']" body)))

(defn document-response
  "Classify one HTTP response and discover any embedded PDF link."
  [{:keys [url content-type body]}]
  (if (or (str/includes? (or content-type "") "application/pdf")
          (and (bytes? body)
               (<= 5 (count body))
               (= "%PDF-" (String. body 0 5 java.nio.charset.StandardCharsets/UTF_8))))
    {:kind :pdf :bytes body}
    (if-let [pdf-link (when (str/includes? (or content-type "") "text/html")
                        (iframe-pdf-link body))]
      (let [decoded-link (-> pdf-link
                             (str/replace "&amp;" "&")
                             (str/replace #"#.*$" ""))]
        {:kind :pdf-link :url (str (.resolve (URI. url) decoded-link))})
      {:kind :unsupported})))
