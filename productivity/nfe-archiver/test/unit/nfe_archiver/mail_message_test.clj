(ns nfe-archiver.mail-message-test
  (:require [clojure.test :refer [deftest is]]
            [nfe-archiver.logic.mail-message :as mail-message]))

(deftest fiscal-links-select-the-invoice-and-decode-html-entities-test
  (let [message {:html (str "<a href=\"https://www.nfe.fazenda.gov.br/portal/consultaRecaptcha.aspx?"
                            "tipoConsulta&#x3D;resumo&amp;nfe&#x3D;00000000000000000000000000000000000000000000\">"
                            "Ver Nota Fiscal</a>"
                            "<a href=\"https://shop.example.invalid/tracking\">Track</a>")}]
    (is (= ["https://www.nfe.fazenda.gov.br/portal/consultaRecaptcha.aspx?tipoConsulta=resumo&nfe=00000000000000000000000000000000000000000000"]
           (mail-message/fiscal-links message)))))

(deftest fiscal-links-allow-whitespace-around-href-equals-test
  (let [message {:html "<a href = \"https://example.invalid/invoice.pdf\">Invoice</a>"}]
    (is (= ["https://example.invalid/invoice.pdf"]
           (mail-message/fiscal-links message)))))

(deftest trailing-punctuation-is-trimmed-without-regex-backtracking-test
  (let [message {:text (str "https://example.invalid/x.pdf" (apply str (repeat 50000 ";")))}]
    (is (= ["https://example.invalid/x.pdf"]
           (mail-message/fiscal-links message)))))

(deftest fiscal-links-ignore-generic-portals-and-insecure-pages-test
  (let [message {:text (str "Invoice https://nfe.sf.prefeitura.sp.gov.br/nfe.aspx?ccm=1&nf=2&cod=SECRET\n"
                            "Verify https://nfe.prefeitura.sp.gov.br/publico/verificacao.aspx\n"
                            "Home https://nfe.prefeitura.sp.gov.br/\n"
                            "Prize http://notadomilhao.prefeitura.sp.gov.br/")}]
    (is (= ["https://nfe.sf.prefeitura.sp.gov.br/nfe.aspx?ccm=1&nf=2&cod=SECRET"]
           (mail-message/fiscal-links message)))))

(deftest issuer-rule-names-a-recurring-medical-document-test
  (let [document {:fiscal-id "00000000000000000000000000000000000000000000000000"
                  :issuer-id "00000000000100"}
        naming-rules {:issuer-names {"00000000000100" "psiquiatra"}}]
    (is (= "psiquiatra"
           (:friendly-name (mail-message/name-fiscal-document document {} naming-rules))))))

(deftest subject-rule-names-a-purchase-from-mail-evidence-test
  (let [document {:fiscal-id "00000000000000000000000000000000000000000000"
                  :issuer-id "00000000000100"}
        message {:subject "Seu pedido de Mop Shark Steam Vapor foi faturado!"}
        naming-rules {:subject-names [{:pattern "Mop Shark" :name "MopShark"}]}]
    (is (= "MopShark"
           (:friendly-name (mail-message/name-fiscal-document document message naming-rules))))))

(deftest unnamed-document-falls-back-to-a-unique-fiscal-label-test
  (let [document {:fiscal-id "12345678901234567890123456789012345678901234"}]
    (is (= "NFe-12345678"
           (:friendly-name (mail-message/name-fiscal-document document {} {}))))))
