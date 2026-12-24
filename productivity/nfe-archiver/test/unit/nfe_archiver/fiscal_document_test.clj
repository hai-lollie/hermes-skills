(ns nfe-archiver.fiscal-document-test
  (:require [clojure.test :refer [deftest is]]
            [nfe-archiver.logic.fiscal-document :as fiscal-document]))

(deftest archive-path-uses-fiscal-year-category-and-friendly-name-test
  (let [document {:issued-on "2026-12-14"
                  :recipient-id "00000000000"
                  :category :shopping
                  :friendly-name "ExampleGadget"}]
    (is (= "Invoices/2026/shopping/00000000000-NFe-Dez-14-ExampleGadget-nfe.pdf"
           (fiscal-document/archive-path "Invoices" document)))))

(deftest print-stamps-alone-do-not-make-a-document-different-test
  (let [printed (fn [at total] (str "Total " total "\nImpresso em " at " Emitido pelo ERP Exemplo"))
        same? fiscal-document/same-printed-content?]
    (is (same? (printed "01/01/2000 as 10:00:00" "1,23") (printed "02/01/2000 às 11:11" "1,23")))
    (is (not (same? (printed "01/01/2000 as 10:00:00" "1,23") (printed "01/01/2000 as 10:00:00" "4,56"))))
    (is (not (same? "Entrega em 01/01/2000 as 10:00" "Entrega em 02/01/2000 as 10:00")))))

(deftest archive-path-without-a-root-starts-at-the-year-test
  (let [document {:issued-on "2026-12-14"
                  :recipient-id "00000000000"
                  :category :shopping
                  :friendly-name "ExampleGadget"}]
    (doseq [archive-root [nil ""]]
      (is (= "2026/shopping/00000000000-NFe-Dez-14-ExampleGadget-nfe.pdf"
             (fiscal-document/archive-path archive-root document))))))

(deftest archive-path-treats-health-like-any-other-category-test
  (let [document {:issued-on "2026-02-02"
                  :recipient-id "00000000000"
                  :category :health
                  :friendly-name "ExampleIssuer"}]
    (is (= "Invoices/2026/health/00000000000-NFe-Fev-02-ExampleIssuer-nfe.pdf"
           (fiscal-document/archive-path "Invoices" document)))))
