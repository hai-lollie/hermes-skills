(ns nfe-archiver.plugin.pdf
  (:require [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [org.apache.pdfbox.text PDFTextStripper]))

(defn read-pdf-text!
  "Extract text from one local PDF and close its document."
  [pdf-path]
  (with-open [document (org.apache.pdfbox.Loader/loadPDF (io/file pdf-path))]
    (str/trim (.getText (PDFTextStripper.) document))))
