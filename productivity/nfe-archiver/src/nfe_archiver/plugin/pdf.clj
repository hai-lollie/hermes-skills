(ns nfe-archiver.plugin.pdf
  (:require [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.nio.file Files StandardCopyOption]
           [org.apache.pdfbox.pdmodel.encryption InvalidPasswordException]
           [org.apache.pdfbox.text PDFTextStripper]))

(defn read-pdf-text!
  "Extract text from one local PDF and close its document."
  [pdf-path]
  (with-open [document (org.apache.pdfbox.Loader/loadPDF (io/file pdf-path))]
    (str/trim (.getText (PDFTextStripper.) document))))

(defn locked?
  "True when the PDF needs a password to be opened."
  [pdf-path]
  (try
    (with-open [_document (org.apache.pdfbox.Loader/loadPDF (io/file pdf-path))]
      false)
    (catch InvalidPasswordException _
      true)
    (catch java.io.IOException _
      false)))

(defn unlock!
  "Rewrite a locked PDF without its password; false when the password does not open it."
  [pdf-path password]
  (let [target (.toPath (io/file pdf-path))
        unlocked (.toPath (io/file (str pdf-path ".unlocked")))]
    (try
      (with-open [document (org.apache.pdfbox.Loader/loadPDF (io/file pdf-path) ^String password)]
        (.setAllSecurityToBeRemoved document true)
        (.save document (.toFile unlocked)))
      (Files/move unlocked target (into-array StandardCopyOption [StandardCopyOption/REPLACE_EXISTING]))
      true
      (catch InvalidPasswordException _
        false)
      (finally
        (Files/deleteIfExists unlocked)))))
