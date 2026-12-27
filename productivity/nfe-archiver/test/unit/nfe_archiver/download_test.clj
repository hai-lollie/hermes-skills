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

(deftest direct-pdf-response-preserves-the-downloaded-bytes-test
  (let [pdf-bytes (.getBytes "%PDF-1.7 fixture" java.nio.charset.StandardCharsets/UTF_8)]
    (is (= {:kind :pdf :bytes pdf-bytes}
           (download/document-response {:url "https://nfe.example.invalid/document.pdf"
                                        :content-type "application/pdf"
                                        :body pdf-bytes})))))

(deftest binary-response-with-pdf-signature-is-accepted-test
  (let [pdf-bytes (.getBytes "%PDF-1.7 fixture" java.nio.charset.StandardCharsets/UTF_8)]
    (is (= {:kind :pdf :bytes pdf-bytes}
           (download/document-response {:url "https://nfe.example.invalid/download"
                                        :content-type "application/octet-stream"
                                        :body pdf-bytes})))))

(deftest html-mislabeled-as-pdf-is-rejected-test
  (let [html-bytes (.getBytes "<html>Sign in required</html>" java.nio.charset.StandardCharsets/UTF_8)]
    (is (= {:kind :unsupported}
           (download/document-response {:url "https://nfe.example.invalid/login"
                                        :content-type "application/pdf"
                                        :body html-bytes})))))

(deftest malformed-iframes-do-not-trigger-quadratic-scan-test
  (let [body (apply str (repeat 10000 "<iframe "))]
    (is (= {:kind :unsupported}
           (download/document-response {:url "https://nfe.example.invalid/"
                                        :content-type "text/html"
                                        :body body})))))

(deftest unclosed-iframe-source-does-not-backtrack-test
  (let [body (str "src=\"" (apply str (repeat 32000 "notaprintpdf")))]
    (is (= {:kind :unsupported}
           (download/document-response {:url "https://nfe.example.invalid/"
                                        :content-type "text/html"
                                        :body body})))))

(deftest iframe-discovery-is-unicode-safe-and-tag-specific-test
  (let [unicode-response {:url "https://nfe.example.invalid/"
                          :content-type "text/html"
                          :body "İ<iframe src=\"notaprintpdf.aspx?ccm=1\">"}
        image-first-response {:url "https://nfe.example.invalid/"
                              :content-type "text/html"
                              :body "<img src=\"notaprintpdf-logo.png\"><iframe src=\"notaprintpdf.aspx\">"}
        mixed-case-response {:url "https://nfe.example.invalid/"
                             :content-type "Text/HTML"
                             :body "<iframe src=\"notaprintpdf.aspx\">"}]
    (is (= "https://nfe.example.invalid/notaprintpdf.aspx?ccm=1"
           (:url (download/document-response unicode-response))))
    (is (= "https://nfe.example.invalid/notaprintpdf.aspx"
           (:url (download/document-response image-first-response))))
    (is (= "https://nfe.example.invalid/notaprintpdf.aspx"
           (:url (download/document-response mixed-case-response))))))

(deftest iframe-tag-boundaries-and-malformed-runs-are-linear-test
  (let [quoted-response {:url "https://nfe.example.invalid/"
                         :content-type "text/html"
                         :body "<iframe title=\"a>b\" src=\"notaprintpdf.aspx\">"}
        malformed-response {:url "https://nfe.example.invalid/"
                            :content-type "text/html"
                            :body (str (apply str (repeat 16000 "<iframe ")) ">")}]
    (is (= "https://nfe.example.invalid/notaprintpdf.aspx"
           (:url (download/document-response quoted-response))))
    (is (= {:kind :unsupported}
           (download/document-response malformed-response)))))

(deftest numeric-html-references-are-decoded-before-fragment-trimming-test
  (let [response {:url "https://nfe.example.invalid/"
                  :content-type "text/html"
                  :body "<iframe src=\"notaprintpdf.aspx?x=1&#38;y=2#zoom=120\">"}]
    (is (= "https://nfe.example.invalid/notaprintpdf.aspx?x=1&y=2"
           (:url (download/document-response response))))))

(deftest html-entities-are-decoded-in-one-pass-test
  (let [response {:url "https://nfe.example.invalid/"
                  :content-type "text/html"
                  :body "<iframe src=\"notaprintpdf.aspx?x=1&amp;#38;y=2\">"}]
    (is (= "https://nfe.example.invalid/notaprintpdf.aspx?x=1&"
           (:url (download/document-response response))))))

(deftest ipv6-unique-local-addresses-are-private-test
  (is (true? (download/private-address? (java.net.InetAddress/getByName "fd00::1"))))
  (is (false? (download/private-address? (java.net.InetAddress/getByName "2001:4860:4860::8888")))))

(deftest iframes-with-a-bare-or-empty-source-are-skipped-test
  (doseq [skipped ["<iframe src>" "<iframe src >" "<iframe src=>" "<iframe src= >"]]
    (is (= "https://nfe.example.invalid/notaprintpdf.aspx"
           (:url (download/document-response {:url "https://nfe.example.invalid/"
                                              :content-type "text/html"
                                              :body (str skipped "<iframe src=\"notaprintpdf.aspx\">")})))
        skipped)))

(deftest spaces-around-the-source-equals-sign-are-accepted-test
  (is (= "https://nfe.example.invalid/notaprintpdf.aspx"
         (:url (download/document-response {:url "https://nfe.example.invalid/"
                                            :content-type "text/html"
                                            :body "<iframe src = \"notaprintpdf.aspx\">"})))))

(deftest the-bare-pdf-signature-is-a-pdf-test
  (let [signature (.getBytes "%PDF-" java.nio.charset.StandardCharsets/UTF_8)]
    (is (= {:kind :pdf :bytes signature}
           (download/document-response {:url "https://nfe.example.invalid/download"
                                        :content-type "application/octet-stream"
                                        :body signature})))))
