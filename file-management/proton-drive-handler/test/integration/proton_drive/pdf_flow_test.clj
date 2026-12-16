(ns proton-drive.pdf-flow-test
  (:require [proton-drive.plugin.handler :as drive]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [org.apache.pdfbox.pdmodel PDDocument PDPage PDPageContentStream]
           [org.apache.pdfbox.pdmodel.font PDType1Font Standard14Fonts$FontName]))

(defn- create-pdf!
  "Create a real PDF fixture for local text reading."
  []
  (let [path (Files/createTempFile "proton-drive-reader" ".pdf" (make-array FileAttribute 0))
        document (PDDocument.)]
    (try
      (.addPage document (PDPage.))
      (with-open [content (PDPageContentStream. document (.getPage document 0))]
        (.beginText content)
        (.setFont content (PDType1Font. Standard14Fonts$FontName/HELVETICA) 12)
        (.newLineAtOffset content 72 720)
        (.showText content "Proton Drive PDF fixture")
        (.endText content))
      (.save document (.toFile path))
      (finally (.close document)))
    {:pdf-path (str path)}))

(defflow local-pdf-text-is-read-from-real-bytes-flow
  {:init create-pdf!}
  (flow/flow "the handler reads text from a local PDF"
             [pdf-path (flow/get-state :pdf-path)
              handler (flow/return (drive/handler {:root "Invoices"} {}))
              text (flow/invoke #(drive/read-pdf-text! handler pdf-path))]
             (match? "Proton Drive PDF fixture" text))
  (flow/flow "the temporary PDF is removed"
             [pdf-path (flow/get-state :pdf-path)]
             (flow/invoke #(Files/deleteIfExists (.toPath (java.io.File. pdf-path))))))
