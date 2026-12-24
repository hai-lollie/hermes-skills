(ns nfe-archiver.plugin.pdf
  (:require [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.nio ByteBuffer]
           [java.nio.file Files StandardCopyOption]
           [java.security MessageDigest]
           [org.apache.pdfbox.pdmodel.encryption InvalidPasswordException]
           [org.apache.pdfbox.pdmodel.interactive.annotation PDAnnotationLink]
           [org.apache.pdfbox.rendering PageDrawer PDFRenderer]
           [org.apache.pdfbox.text PDFTextStripper]))

(defn read-pdf-text!
  "Extract text from one local PDF and close its document."
  [pdf-path]
  (with-open [document (org.apache.pdfbox.Loader/loadPDF (io/file pdf-path))]
    (str/trim (.getText (PDFTextStripper.) document))))

(defn- textless-renderer
  "Renders images and vector art, leaving every glyph out."
  [document]
  (proxy [PDFRenderer] [document]
    (createPageDrawer [parameters]
      (proxy [PageDrawer] [parameters]
        (showGlyph [_matrix _font _code _displacement])))))

(defn- page-digest
  "SHA-256 of one rendered page, its longest side bounded to 1500 pixels."
  [^PDFRenderer renderer document index]
  (let [box (.getCropBox (.getPage document index))
        image (.renderImage renderer index (float (/ 1500 (max (.getWidth box) (.getHeight box)))))
        width (.getWidth image)
        pixels (.getRGB image 0 0 width (.getHeight image) nil 0 width)
        buffer (ByteBuffer/allocate (* 4 (alength pixels)))]
    (.put (.asIntBuffer buffer) pixels)
    [width (vec (.digest (MessageDigest/getInstance "SHA-256") (.array buffer)))]))

(defn drawing!
  "What each page draws besides its text; nil when annotations make that unknowable."
  [pdf-path]
  (with-open [document (org.apache.pdfbox.Loader/loadPDF (io/file pdf-path))]
    (when (every? #(instance? PDAnnotationLink %)
                  (mapcat #(.getAnnotations %) (.getPages document)))
      (let [renderer (textless-renderer document)]
        (mapv #(page-digest renderer document %) (range (.getNumberOfPages document)))))))

(defn same-drawing!
  "True when two PDFs draw the same besides their text; false when that cannot be told."
  [pdf-path other-pdf-path]
  (try
    (let [drawn (drawing! pdf-path)]
      (and (some? drawn) (= drawn (drawing! other-pdf-path))))
    (catch Exception _
      false)))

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
