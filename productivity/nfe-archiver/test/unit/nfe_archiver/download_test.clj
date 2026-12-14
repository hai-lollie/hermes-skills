(ns nfe-archiver.download-test
  (:require [clojure.test :refer [deftest is]]
            [nfe-archiver.logic.download :as download]))

(deftest nfse-html-response-resolves-the-iframe-against-the-final-url-test
  (let [response {:url "https://nfe.example.invalid/contribuinte/notaprint.aspx?ccm=1&nf=2&cod=SECRET"
                  :content-type "text/html"
                  :body "<html><iframe src=\"notaprintpdf.aspx?ccm=1&amp;nf=2&amp;cod=SECRET#zoom=120\"></iframe></html>"}]
    (is (= {:kind :pdf-link
            :url "https://nfe.example.invalid/contribuinte/notaprintpdf.aspx?ccm=1&nf=2&cod=SECRET"}
           (download/document-response response)))))
