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
