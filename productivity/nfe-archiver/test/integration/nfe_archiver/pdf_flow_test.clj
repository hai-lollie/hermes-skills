(ns nfe-archiver.pdf-flow-test
  (:require [clojure.test :refer [deftest is]]
            [nfe-archiver.plugin.pdf :as pdf]
            [nfe-archiver.workspace :as workspace]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
           [org.apache.pdfbox.pdmodel PDDocument PDPage PDPageContentStream]
           [org.apache.pdfbox.pdmodel.common PDRectangle]
           [org.apache.pdfbox.pdmodel.font PDType1Font Standard14Fonts$FontName]))

(defn- create-pdf!
  "Create a small real PDF fixture and return its path."
  []
  (let [path (workspace/temp-file! "nfe-archiver-reader" ".pdf")
        document (PDDocument.)]
    (try
      (.addPage document (PDPage.))
      (with-open [content (PDPageContentStream. document (.getPage document 0))]
        (.beginText content)
        (.setFont content (PDType1Font. Standard14Fonts$FontName/HELVETICA) 12)
        (.newLineAtOffset content 72 720)
        (.showText content "DANFE integration fixture")
        (.endText content))
      (.save document (.toFile path))
      (finally (.close document)))
    {:pdf-path (str path)}))

(defn- text-runs-pdf!
  "Save a one-page landscape PDF, 1500 by 750 points, showing each Courier text run."
  [runs]
  (let [path (workspace/temp-file! "nfe-archiver-drawing" ".pdf")]
    (with-open [document (PDDocument.)]
      (let [page (PDPage. (PDRectangle. 1500 750))]
        (.addPage document page)
        (with-open [content (PDPageContentStream. document page)]
          (doseq [{:keys [text x scale]} runs]
            (.beginText content)
            (.setFont content (PDType1Font. Standard14Fonts$FontName/COURIER) 10)
            (.setHorizontalScaling content (float scale))
            (.newLineAtOffset content x 700)
            (.showText content text)
            (.endText content))))
      (.save document (.toFile path)))
    (str path)))

(deftest a-landscape-page-is-drawn-at-most-1500-pixels-wide-test
  (is (= [1500 1500] (mapv first (pdf/drawing! (text-runs-pdf! [{:text "M" :x 100 :scale 100}]))))))

(deftest text-covering-the-same-boxes-draws-alike-test
  (is (true? (pdf/same-drawing! (text-runs-pdf! [{:text "MM" :x 100 :scale 100}])
                                (text-runs-pdf! [{:text "M" :x 100 :scale 200}])))))

(defflow pdf-reader-extracts-real-document-text-flow
  {:init create-pdf!}
  (flow/flow "the adapter reads text from real PDF bytes"
             [pdf-path (flow/get-state :pdf-path)
              extracted (flow/invoke #(pdf/read-pdf-text! pdf-path))]
             (match? "DANFE integration fixture" extracted))
  (flow/flow "the temporary PDF is removed"
             [pdf-path (flow/get-state :pdf-path)]
             (flow/invoke #(Files/deleteIfExists (.toPath (java.io.File. pdf-path))))))
