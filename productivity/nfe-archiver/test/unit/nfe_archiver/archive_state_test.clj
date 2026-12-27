(ns nfe-archiver.archive-state-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [nfe-archiver.logic.archive :as archive]))

(deftest a-fiscal-document-has-one-pending-outbox-entry-test
  (let [document {:fiscal-id "00000000000000000000000000000000000000000000"
                  :local-path "/runtime/health.pdf"
                  :remote-path "Invoices/2026/health/00000000000-Fev02-ExampleIssuer-nfe.pdf"
                  :sha256 "abc123"}
        state (archive/record-document {} document)]
    (is (match? {:pending {(:fiscal-id document) document}}
                (archive/record-document state document)))))

(deftest verified-upload-moves-the-document-to-archived-test
  (let [document {:fiscal-id "00000000000000000000000000000000000000000000"
                  :local-path "/runtime/health.pdf"
                  :remote-path "Invoices/2026/health/invoice.pdf"
                  :sha256 "abc123"}
        pending (archive/record-document {} document)
        verification {:verified-at "2026-12-14T18:00:00-03:00" :size 12345}]
    (is (match? {:pending {}
                 :archived {(:fiscal-id document) (merge (dissoc document :local-path) verification)}}
                (archive/acknowledge-document pending (:fiscal-id document) verification)))))

(deftest archived-document-does-not-return-to-the-outbox-test
  (let [document {:fiscal-id "00000000000000000000000000000000000000000000"
                  :local-path "/runtime/health.pdf"
                  :remote-path "Invoices/2026/health/invoice.pdf"
                  :sha256 "abc123"}
        pending (archive/record-document {} document)
        archived (archive/acknowledge-document pending (:fiscal-id document) {:verified-at "2026-12-14"})]
    (is (= archived (archive/record-document archived document)))))

(deftest different-invoices-never-share-a-destination-path-test
  (let [first-document {:fiscal-id "00000000000000000000000000000000000000000000"
                        :remote-path "Invoices/2026/shopping/ExampleGadget-nfe.pdf"}
        second-document {:fiscal-id "00000000000000000000000000000000000000000001"
                         :remote-path "Invoices/2026/shopping/ExampleGadget-nfe.pdf"}
        state (archive/record-document {} first-document)]
    (is (= "Invoices/2026/shopping/ExampleGadget-00000000000000000000000000000000000000000001-nfe.pdf"
           (get-in (archive/record-document state second-document)
                   [:pending (:fiscal-id second-document) :remote-path])))))

(deftest colliding-invoices-with-the-same-id-suffix-still-diverge-test
  (let [documents [{:fiscal-id "00000000000000000000000000000000000000000000"
                    :remote-path "Invoices/2026/shopping/ExampleGadget-nfe.pdf"}
                   {:fiscal-id "11111111111111111111111111111111111100000001"
                    :remote-path "Invoices/2026/shopping/ExampleGadget-nfe.pdf"}
                   {:fiscal-id "22222222222222222222222222222222222200000001"
                    :remote-path "Invoices/2026/shopping/ExampleGadget-nfe.pdf"}]
        state (reduce archive/record-document {} documents)
        third-id (:fiscal-id (last documents))]
    (is (= (str "Invoices/2026/shopping/ExampleGadget-" third-id "-nfe.pdf")
           (get-in state [:pending third-id :remote-path])))))

(deftest suffixed-destination-is-checked-for-another-collision-test
  (let [documents [{:fiscal-id "A" :remote-path "ExampleGadget-nfe.pdf"}
                   {:fiscal-id "C" :remote-path "ExampleGadget-B-nfe.pdf"}
                   {:fiscal-id "B" :remote-path "ExampleGadget-nfe.pdf"}]
        state (reduce archive/record-document {} documents)]
    (is (= "ExampleGadget-B-B-nfe.pdf"
           (get-in state [:pending "B" :remote-path])))))

(deftest generic-pdf-destination-collisions-always-progress-test
  (let [documents [{:fiscal-id "A" :remote-path "invoice.pdf"}
                   {:fiscal-id "C" :remote-path "invoice-B.pdf"}
                   {:fiscal-id "B" :remote-path "invoice.pdf"}]
        state (reduce archive/record-document {} documents)]
    (is (= "invoice-B-B.pdf"
           (get-in state [:pending "B" :remote-path])))))

(deftest acknowledgement-drops-the-local-pdf-path-test
  (let [document {:fiscal-id "00000000000000000000000000000000000000000000"
                  :local-path "/runtime/health.pdf"
                  :remote-path "Invoices/2026/health/invoice.pdf"}
        pending (archive/record-document {} document)
        archived (archive/acknowledge-document pending (:fiscal-id document) {:verified-at "2026-12-14"})]
    (is (nil? (get-in archived [:archived (:fiscal-id document) :local-path])))))

(deftest queued-mail-outside-this-sweep-stays-queued-test
  (let [earlier {:provider :proton :envelope-id "1" :message-id "rfc-earlier" :fiscal-ids #{"a"}}
        state {:mail-to-mark {"rfc-earlier" earlier}}]
    (is (= {"rfc-earlier" earlier}
           (:mail-to-mark (archive/queue-mail state [] [] #{}))))))

(deftest queued-mail-with-any-revised-document-is-dropped-test
  (let [mixed {:provider :proton :envelope-id "2" :message-id "rfc-mixed" :fiscal-ids #{"kept" "revised"}}
        state {:mail-to-mark {"rfc-mixed" mixed}}]
    (is (= {} (:mail-to-mark (archive/queue-mail state [] [] #{"revised"}))))))
