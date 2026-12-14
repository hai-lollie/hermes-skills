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
