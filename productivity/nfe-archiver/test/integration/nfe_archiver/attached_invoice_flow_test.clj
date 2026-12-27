(ns nfe-archiver.attached-invoice-flow-test
  (:require [clojure.test :refer [are deftest is testing]]
            [nfe-archiver.logic.mail-message :as mail-message]
            [nfe-archiver.plugin.cli :as cli]
            [nfe-archiver.plugin.download :as download]
            [nfe-archiver.plugin.state-store :as store]
            [nfe-archiver.scripted-mail :as scripted-mail]
            [nfe-archiver.workspace :as workspace])
  (:import [org.apache.pdfbox.pdmodel PDDocument PDPage PDPageContentStream]
           [org.apache.pdfbox.pdmodel.font PDType1Font Standard14Fonts$FontName]))

(defn- pdf-bytes
  "A synthetic one-page PDF holding the given lines."
  [lines]
  (let [output (java.io.ByteArrayOutputStream.)]
    (with-open [document (PDDocument.)]
      (.addPage document (PDPage.))
      (with-open [content (PDPageContentStream. document (.getPage document 0))]
        (.beginText content)
        (.setFont content (PDType1Font. Standard14Fonts$FontName/HELVETICA) 10)
        (.setLeading content 14)
        (.newLineAtOffset content 40 760)
        (doseq [line lines]
          (.showText content line)
          (.newLine content))
        (.endText content))
      (.save document output))
    (.toByteArray output)))

(def ^:private invoice
  (delay (pdf-bytes ["DANFE Documento Auxiliar da Nota Fiscal"
                     "Chave de acesso 0000 0000 0000 0000 0000 0000 0000 0000 0000 0000 0000"
                     "CPF 000.000.000-00 Data de emissão 03/03/2026"])))

(def ^:private payment-slip
  (delay (pdf-bytes ["Boleto de pagamento, sem nota"])))

(defn- sweep!
  "Archive one scripted message whose link download fails as given."
  [{:keys [part content link-failure bills]}]
  (let [directory (workspace/workspace! "nfe-attached")
        mail (scripted-mail/mail-provider
              {:envelopes [{:id "1"}]
               :read (fn [_envelope]
                       {:messageId "rfc-1"
                        :date "2026-03-10T12:00:00Z"
                        :from [{:email "billing@shop.example"}]
                        :subject "Synthetic order"
                        :text "https://shop.example.invalid/danfe/invoice.pdf"
                        :parts [(merge {:id "5" :role "attachment"} part)]})
               :attachment (fn [_message _attachment] content)})
        settings {:mail {:queries ["subject:nfe"]}
                  :destination {:type :proton-drive}
                  :bills bills
                  :runtime-dir directory
                  :state-file (str directory "/archive.edn")
                  :tempfile (str directory "/archive.edn.tmp")
                  :plan-file (str directory "/pending.edn")}
        summary (with-redefs [download/download-pdf!
                              (fn [_url _path]
                                (throw (ex-info "synthetic link failure" {:reason link-failure})))]
                  (binding [*out* (java.io.StringWriter.)]
                    (cli/main! {:command :archive :mail-providers [mail] :settings settings})))]
    (assoc summary :pending-count (count (:pending (store/read-state! (:state-file settings)))))))

(def ^:private pdf-part
  {:mime "application/pdf" :filename "danfe.pdf"})

(deftest a-link-is-not-a-failure-when-the-attached-invoice-was-read
  (doseq [link-failure [:unsupported-download :download-failed]]
    (testing link-failure
      (is (= {:pending 1 :pending-count 1 :challenges 0 :errors [] :coverage [] :covered-links 1}
             (sweep! {:part pdf-part :content @invoice :link-failure link-failure}))))))

(deftest a-link-still-counts-when-the-attachment-holds-no-invoice
  (is (= {:challenges 1 :pending-count 0}
         (select-keys (sweep! {:part pdf-part :content @payment-slip :link-failure :unsupported-download})
                      [:challenges :pending-count :covered-links])))
  (is (= [{:message-id "rfc-1" :reason :download-failed}]
         (:errors (sweep! {:part pdf-part :content @payment-slip :link-failure :download-failed})))))

(deftest a-failed-link-still-counts-when-only-a-bill-is-attached
  (let [bill (pdf-bytes ["Vencimento 01/01/2000 Total a pagar 1,23 CPF 000.000.000-00"])
        summary (sweep! {:part pdf-part
                         :content bill
                         :link-failure :download-failed
                         :bills {"shop.example" {:company "gas-exemplo" :category "utility-bills"}}})]
    (is (= 1 (:pending-count summary)))
    (is (= [{:message-id "rfc-1" :reason :download-failed}] (:errors summary)))
    (is (not (contains? summary :covered-links)))))

(deftest a-refused-link-keeps-its-reason
  (is (= [{:message-id "rfc-1" :reason :private-address}]
         (:errors (sweep! {:part pdf-part :content @payment-slip :link-failure :private-address})))))

(deftest a-pdf-sent-with-a-generic-type-is-opened-and-verified
  (is (= 1 (:pending-count (sweep! {:part {:mime "application/octet-stream" :filename "NOTA.PDF"}
                                    :content @invoice
                                    :link-failure :download-failed})))))

(deftest an-attached-pdf-is-recognised-by-type-or-file-name
  (are [part expected] (= expected (mail-message/pdf-attachment? part))
    {:role "attachment" :mime "application/pdf"} true
    {:role "attachment" :mime "application/octet-stream" :filename "a.PDF"} true
    {:role "attachment" :mime "application/octet-stream" :filename "a.zip"} false
    {:role "attachment" :mime "text/xml"} false
    {:role "inline" :mime "application/pdf" :filename "a.pdf"} false))
