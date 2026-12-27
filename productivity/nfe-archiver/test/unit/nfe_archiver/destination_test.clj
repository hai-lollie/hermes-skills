(ns nfe-archiver.destination-test
  (:require [clojure.test :refer [deftest is]]
            [nfe-archiver.plugin.destination :as destination]))

(deftest proton-drive-root-is-configurable-test
  (let [handler (destination/destination-handler
                 {:destination {:type :proton-drive :root "CustomRoot"}} {})
        document {:issued-on "2026-12-14"
                  :recipient-id "00000000000"
                  :category :shopping
                  :friendly-name "ExampleGadget"}]
    (is (= "CustomRoot/2026/shopping/00000000000-NFe-Dez-14-ExampleGadget-nfe.pdf"
           (destination/remote-path handler document)))))

(deftest proton-drive-defaults-to-the-drive-root-test
  (let [handler (destination/destination-handler {:destination {:type :proton-drive}} {})
        document {:issued-on "2026-12-14"
                  :recipient-id "00000000000"
                  :category :shopping
                  :friendly-name "ExampleGadget"}]
    (is (= "2026/shopping/00000000000-NFe-Dez-14-ExampleGadget-nfe.pdf"
           (destination/remote-path handler document)))))

(deftest proton-drive-exposes-its-duplicate-policy-test
  (let [handler (destination/destination-handler
                 {:destination {:type :proton-drive :root "Invoices" :override true}} {})]
    (is (= {:override true} (destination/upload-policy handler)))))

(deftest an-injected-destination-never-overrides-test
  (let [handler (destination/destination-handler
                 {:destination {:type :injected :root "Invoices" :override true}} {})]
    (is (= {:override false} (destination/upload-policy handler)))))

(deftest proton-upload-normalizes-unexpected-statuses-to-needs-review-test
  (let [handler (destination/destination-handler
                 {:destination {:type :proton-drive :root "Invoices"}}
                 {:upload! (fn [_document] {:status :unexpected})})]
    (is (= :needs-review
           (:status (destination/upload! handler {:remote-path "Invoices/2026/health/invoice.pdf"}))))))

(deftest checksum-matched-duplicate-is-an-uploaded-equivalent-test
  (is (= :uploaded
         (destination/delivery-status {:action :ignore :reason :checksum-match})))
  (is (= :ignored
         (destination/delivery-status {:action :ignore :reason :override-disabled}))))
