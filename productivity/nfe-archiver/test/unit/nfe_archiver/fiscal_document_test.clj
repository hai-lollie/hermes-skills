(ns nfe-archiver.fiscal-document-test
  (:require [clojure.test :refer [deftest is]]
            [nfe-archiver.logic.fiscal-document :as fiscal-document]))

(deftest archive-path-uses-fiscal-year-category-and-friendly-name-test
  (let [document {:issued-on "2026-12-14"
                  :recipient-id "00000000000"
                  :category :shopping
                  :friendly-name "MopShark"}]
    (is (= "Proton/NFe/2026/shopping/00000000000-MopShark-nfe.pdf"
           (fiscal-document/archive-path "Proton/NFe" document)))))
