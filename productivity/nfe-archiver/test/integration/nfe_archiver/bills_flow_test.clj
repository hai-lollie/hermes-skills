(ns nfe-archiver.bills-flow-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is testing]]
            [nfe-archiver.plugin.cli :as cli]
            [nfe-archiver.plugin.pdf :as pdf]
            [nfe-archiver.plugin.state-store :as store]
            [nfe-archiver.scripted-mail :as scripted-mail]
            [nfe-archiver.workspace :as workspace])
  (:import [org.apache.pdfbox.pdmodel PDDocument PDPage PDPageContentStream]
           [org.apache.pdfbox.pdmodel.encryption AccessPermission StandardProtectionPolicy]
           [org.apache.pdfbox.pdmodel.font PDType1Font Standard14Fonts$FontName]))

(defn- pdf-bytes
  "A synthetic one-page PDF, locked with `password` when one is given."
  [lines password]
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
      (when password
        (.protect document (StandardProtectionPolicy. "owner-secret" password (AccessPermission.))))
      (.save document output))
    (.toByteArray output)))

(def ^:private gas-bill-lines
  ["Conta de gás" "Vencimento 01.01.2000" "Total a pagar 1,23" "CPF/CNPJ: 000.000.000-00"])

(def ^:private rules
  {"gas.example" {:company "gas-exemplo" :category "utility-bills"}})

(defn- sweep!
  "Archive one attachment from billing@gas.example under the given settings."
  [content extra-settings]
  (let [directory (workspace/workspace! "nfe-bills")
        mail (scripted-mail/mail-provider
              {:envelopes [{:id "1"}]
               :read (fn [_envelope]
                       {:messageId "rfc-bill"
                        :date "2026-03-10T12:00:00Z"
                        :from [{:email "billing@gas.example"}]
                        :subject "Synthetic bill"
                        :parts [{:id "2" :role "attachment" :mime "application/pdf"}]})
               :attachment (fn [_message _attachment] content)})
        settings (merge {:mail {:queries ["subject:conta"]}
                         :destination {:type :proton-drive}
                         :runtime-dir directory
                         :state-file (str directory "/archive.edn")
                         :tempfile (str directory "/archive.edn.tmp")
                         :plan-file (str directory "/pending.edn")}
                        extra-settings)
        output (java.io.StringWriter.)
        summary (binding [*out* output]
                  (cli/main! {:command :archive :mail-providers [mail] :settings settings}))]
    {:summary summary
     :output (str output)
     :pending (first (vals (:pending (store/read-state! (:state-file settings)))))
     :plan (edn/read-string (slurp (:plan-file settings)))
     :pdfs (->> (file-seq (java.io.File. directory "downloads"))
                (filter #(.isFile ^java.io.File %))
                count)}))

(deftest a-locked-bill-opens-with-the-sender-password-and-is-kept-without-one
  (let [{:keys [summary pending]} (sweep! (pdf-bytes gas-bill-lines "123")
                                          {:bills rules :pdf-passwords {"gas.example" "123"}})]
    (is (= "2026/utility-bills/00000000000-NFe-Mar-10-gas-exemplo-nfe.pdf" (:remote-path pending)))
    (is (re-find #"Vencimento 01\.01\.2000" (pdf/read-pdf-text! (:local-path pending)))
        "the stored copy opens without any password")
    (is (= (:sha256 pending) (store/file-sha256! (:local-path pending))))
    (is (not (contains? summary :locked)))))

(deftest a-locked-file-that-cannot-be-opened-is-listed-for-the-operator
  (doseq [passwords [{} {"gas.example" "999"} {"other.example" "123"}]]
    (testing (pr-str passwords)
      (let [{:keys [summary plan pdfs output]} (sweep! (pdf-bytes gas-bill-lines "123")
                                                       {:bills rules :pdf-passwords passwords})]
        (is (= 1 (:locked summary)))
        (is (= 0 (:pending summary)))
        (is (= [] (:errors summary)))
        (is (= [{:message-id "rfc-bill" :sender "billing@gas.example"}] (:locked plan)))
        (is (= 0 pdfs))
        (is (not (re-find #"gas\.example" output)) "reports carry counts, not who bills you")))))

(deftest a-bill-from-a-sender-without-a-rule-is-listed-as-unclassified
  (let [{:keys [summary plan pdfs]} (sweep! (pdf-bytes gas-bill-lines nil) {})]
    (is (= 1 (:unclassified summary)))
    (is (= [{:message-id "rfc-bill" :sender "billing@gas.example"}] (:unclassified plan)))
    (is (= 0 (:pending summary)))
    (is (= 0 pdfs))))

(deftest an-excluded-document-is-never-filed-even-under-a-sender-rule
  (let [trade-note ["Nota de Negociação" "Vencimento 01.01.2000" "Total a pagar 1,23" "CPF 000.000.000-00"]]
    (doseq [bill-rules [rules {}]]
      (let [{:keys [summary pdfs]} (sweep! (pdf-bytes trade-note nil)
                                           {:bills bill-rules :bill-exclusions ["nota de negociação"]})]
        (is (= 0 (:pending summary)))
        (is (not (contains? summary :unclassified)) "it is not offered to the operator either")
        (is (= 0 pdfs))))))

(deftest a-locked-file-whose-subject-is-excluded-is-not-offered-to-the-operator
  (let [{:keys [summary pdfs]} (sweep! (pdf-bytes gas-bill-lines "123")
                                       {:bill-exclusions ["synthetic bill"]})]
    (is (= 0 (:pending summary)))
    (is (not (contains? summary :locked)))
    (is (= 0 pdfs))))

(deftest public-exclusions-cover-what-is-not-owed-test
  (let [settings (edn/read-string (slurp "config.edn"))]
    (doseq [[option phrases] {:bill-exclusions ["nota de negociação" "nota de corretagem" "informe de rendimentos"
                                                "extrato de conta" "comprovante de pagamento"]
                              :subject-exclusions ["boleto quitado" "boleto pago" "fatura quitada"]}
            phrase phrases]
      (is (contains? (set (option settings)) phrase) phrase))))

(deftest a-paid-subject-drops-the-bill
  (let [{:keys [summary pdfs]} (sweep! (pdf-bytes gas-bill-lines nil)
                                       {:bills rules :subject-exclusions ["synthetic bill"]})]
    (is (= 0 (:pending summary)))
    (is (= 0 pdfs))))

(deftest a-document-that-is-no-bill-is-neither-filed-nor-listed
  (let [{:keys [summary]} (sweep! (pdf-bytes ["Condições gerais, vencimento 01.01.2000"] nil) {:bills rules})]
    (is (= 0 (:pending summary)))
    (is (not (contains? summary :unclassified)))))

(deftest a-leftover-that-cannot-be-deleted-does-not-stop-the-sweep
  (let [read-text pdf/read-pdf-text!
        locked-folders (atom [])
        {:keys [summary]} (with-redefs [pdf/read-pdf-text! (fn [path]
                                                             (let [folder (.getParentFile (java.io.File. ^String path))]
                                                               (swap! locked-folders conj folder)
                                                               (.setWritable folder false)
                                                               (read-text path)))]
                            (sweep! (pdf-bytes ["Condições gerais, vencimento 01.01.2000"] nil) {:bills rules}))]
    (run! #(.setWritable ^java.io.File % true) @locked-folders)
    (is (= 1 (count @locked-folders)))
    (is (= 0 (:pending summary)))
    (is (= [] (:errors summary)))))

(deftest a-sender-rule-also-places-that-senders-invoices
  (let [invoice ["DANFE" "Chave de acesso 0000 0000 0000 0000 0000 0000 0000 0000 0000 0000 0000"
                 "CPF 000.000.000-00" "Data de emissão 03/03/2026"]
        {:keys [pending]} (sweep! (pdf-bytes invoice nil) {:bills rules})]
    (is (= "2026/utility-bills/00000000000-NFe-Mar-03-gas-exemplo-nfe.pdf" (:remote-path pending)))))
