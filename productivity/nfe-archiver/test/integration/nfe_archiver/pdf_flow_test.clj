(ns nfe-archiver.pdf-flow-test
  (:require [nfe-archiver.plugin.pdf :as pdf]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [org.apache.pdfbox.pdmodel PDDocument PDPage PDPageContentStream]
           [org.apache.pdfbox.pdmodel.font PDType1Font Standard14Fonts$FontName]))

(defn- create-pdf!
  "Create a small real PDF fixture and return its path."
  []
  (let [path (Files/createTempFile "nfe-archiver-reader" ".pdf" (make-array FileAttribute 0))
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

(defflow pdf-reader-extracts-real-document-text-flow
  {:init create-pdf!}
  (flow/flow "the adapter reads text from real PDF bytes"
             [pdf-path (flow/get-state :pdf-path)
              extracted (flow/invoke #(pdf/read-pdf-text! pdf-path))]
             (match? "DANFE integration fixture" extracted))
  (flow/flow "the temporary PDF is removed"
             [pdf-path (flow/get-state :pdf-path)]
             (flow/invoke #(Files/deleteIfExists (.toPath (java.io.File. pdf-path))))))
