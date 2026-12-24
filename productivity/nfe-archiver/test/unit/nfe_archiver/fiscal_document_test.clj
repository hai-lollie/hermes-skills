(ns nfe-archiver.fiscal-document-test
  (:require [clojure.test :refer [deftest is]]
            [nfe-archiver.logic.fiscal-document :as fiscal-document]))

(deftest archive-path-uses-fiscal-year-category-and-friendly-name-test
  (let [document {:issued-on "2026-12-14"
                  :recipient-id "00000000000"
                  :category :shopping
                  :friendly-name "ExampleGadget"}]
    (is (= "Invoices/2026/shopping/00000000000-ExampleGadget-nfe.pdf"
           (fiscal-document/archive-path "Invoices" document)))))

(deftest archive-path-without-a-root-starts-at-the-year-test
  (let [document {:issued-on "2026-12-14"
                  :recipient-id "00000000000"
                  :category :shopping
                  :friendly-name "ExampleGadget"}]
    (doseq [archive-root [nil ""]]
      (is (= "2026/shopping/00000000000-ExampleGadget-nfe.pdf"
             (fiscal-document/archive-path archive-root document))))))

(deftest archive-path-includes-health-service-day-test
  (let [document {:issued-on "2026-02-02"
                  :service-on "2026-02-02"
                  :recipient-id "00000000000"
                  :category :health
                  :friendly-name "ExampleIssuer"}]
    (is (= "Invoices/2026/health/00000000000-Fev02-ExampleIssuer-nfe.pdf"
           (fiscal-document/archive-path "Invoices" document)))))
