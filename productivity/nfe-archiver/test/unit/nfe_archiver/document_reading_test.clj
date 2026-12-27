(ns nfe-archiver.document-reading-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [nfe-archiver.logic.fiscal-document :as fiscal-document]))

(def ^:private shopping-danfe
  "RECEBEMOS DE LOJA EXEMPLO LTDA OS PRODUTOS CONSTANTES DA NOTA FISCAL
   DANFE Documento Auxiliar da Nota Fiscal Eletrônica
   Chave de acesso 0000 0000 0000 0000 0000 0000 0000 0000 0000 0000 0000
   Destinatário/Remetente
   Nome / Razão Social CNPJ / CPF Data de emissão
   Cliente Exemplo 000.000.000-00 03/03/2026
   Itens da nota fiscal
   Código Descrição do produto/serviço
   PROD1 Produto Exemplo")

(def health-terms ["consulta médica"])

(deftest shopping-danfe-supplies-archive-metadata-test
  (is (match? {:fiscal-id "00000000000000000000000000000000000000000000"
               :issued-on "2026-03-03"
               :recipient-id "00000000000"
               :category :shopping}
              (fiscal-document/read-fiscal-document shopping-danfe health-terms))))

(deftest contiguous-nfe-access-key-is-accepted-test
  (let [access-key "00000000000000000000000000000000000000000000"
        text (str "DANFE Documento Auxiliar "
                  "Chave de acesso " access-key " "
                  "Destinatário/Remetente "
                  "Nome / Razão Social CNPJ / CPF Data de emissão "
                  "Cliente Exemplo 000.000.000-00 03/03/2026 "
                  "Itens da nota fiscal")]
    (is (= access-key
           (:fiscal-id (fiscal-document/read-fiscal-document text health-terms))))))

(deftest repeated-date-labels-use-bounded-field-searches-test
  (let [text (str "DANFE Documento Auxiliar "
                  "Chave de acesso 00000000000000000000000000000000000000000000 "
                  "Destinatário/Remetente Cliente Exemplo 000.000.000-00 "
                  (apply str (repeat 10000 "Data de emissão "))
                  "03/03/2026 Itens da nota fiscal")]
    (is (= "2026-03-03"
           (:issued-on (fiscal-document/read-fiscal-document text health-terms))))))

(deftest earliest-issue-date-header-wins-over-later-guia-label-test
  (let [text (str "Data e Hora de Emissão 02/02/2026 12:00:00 "
                  "Identificador Nacional: 00000000000000000000000000000000000000000000000000 "
                  "PRESTADOR DE SERVIÇOS CPF/CNPJ: 00.000.000/0001-00 "
                  "TOMADOR DE SERVIÇOS CPF/CNPJ: 000.000.000-00 "
                  "CONSULTA MÉDICA Data de emissão da guia 03/03/2026")]
    (is (= "2026-02-02"
           (:issued-on (fiscal-document/read-fiscal-document text health-terms))))))

(deftest cnpj-recipient-is-accepted-in-both-document-formats-test
  (let [cnpj-danfe (str "DANFE Documento Auxiliar "
                        "Chave de acesso 0000 0000 0000 0000 0000 0000 0000 0000 0000 0000 0000 "
                        "Destinatário/Remetente "
                        "Nome / Razão Social CNPJ / CPF Data de emissão "
                        "Empresa Exemplo 00.000.000/0001-00 03/03/2026 "
                        "Itens da nota fiscal Descrição do produto/serviço")
        cnpj-nfse (str "Data e Hora de Emissão 02/02/2026 12:00:00 "
                       "Identificador Nacional: 00000000000000000000000000000000000000000000000000 "
                       "PRESTADOR DE SERVIÇOS CPF/CNPJ: 00.000.000/0001-00 "
                       "TOMADOR DE SERVIÇOS Nome/Razão Social: EMPRESA EXEMPLO "
                       "CPF/CNPJ: 00.000.000/0001-00 CONSULTA MÉDICA")]
    (is (= "00000000000100" (:recipient-id (fiscal-document/read-fiscal-document cnpj-danfe health-terms))))
    (is (= "00000000000100" (:recipient-id (fiscal-document/read-fiscal-document cnpj-nfse health-terms))))))

(deftest issuer-cpf-is-not-replaced-by-recipient-cnpj-test
  (let [text (str "Data e Hora de Emissão 02/02/2026 "
                  "Identificador Nacional: 00000000000000000000000000000000000000000000000000 "
                  "PRESTADOR DE SERVIÇOS CPF/CNPJ: 123.456.789-00 "
                  "TOMADOR DE SERVIÇOS CPF/CNPJ: 12.345.678/0001-90 "
                  "CONSULTA MÉDICA")]
    (is (match? {:issuer-id "12345678900" :recipient-id "12345678000190"}
                (fiscal-document/read-fiscal-document text health-terms)))))

(deftest long-danfe-recipient-layout-gap-is-accepted-test
  (let [text (str "DANFE Documento Auxiliar "
                  "Chave de acesso 00000000000000000000000000000000000000000000 "
                  "Destinatário/Remetente "
                  (apply str (repeat 100 "layout "))
                  "Cliente Exemplo 000.000.000-00 "
                  "Data de emissão 03/03/2026 Itens da nota fiscal")]
    (is (= "00000000000"
           (:recipient-id (fiscal-document/read-fiscal-document text health-terms))))))

(deftest recipient-search-stops-before-transporter-section-test
  (let [text (str "DANFE Documento Auxiliar "
                  "Chave de acesso 00000000000000000000000000000000000000000000 "
                  "Destinatário/Remetente CONSUMIDOR NÃO IDENTIFICADO "
                  (apply str (repeat 100 "layout "))
                  "TRANSPORTADOR/VOLUMES CNPJ 12.345.678/0001-90 "
                  "Data de emissão 03/03/2026")]
    (is (nil? (fiscal-document/read-fiscal-document text health-terms)))))

(deftest recipient-name-containing-transportadora-is-not-a-heading-test
  (let [text (str "DANFE Documento Auxiliar "
                  "Chave de acesso 00000000000000000000000000000000000000000000 "
                  "Destinatário/Remetente TRANSPORTADORA EXEMPLO LTDA 12.345.678/0001-90 "
                  "Data de emissão 03/03/2026")]
    (is (= "12345678000190"
           (:recipient-id (fiscal-document/read-fiscal-document text health-terms))))))

(deftest transporter-heading-allows-space-before-slash-test
  (let [text (str "DANFE Documento Auxiliar "
                  "Chave de acesso 00000000000000000000000000000000000000000000 "
                  "Destinatário/Remetente CONSUMIDOR NÃO IDENTIFICADO "
                  "TRANSPORTADOR / VOLUMES CNPJ 12.345.678/0001-90 "
                  "Data de emissão 03/03/2026")]
    (is (nil? (fiscal-document/read-fiscal-document text health-terms)))))

(deftest medical-nfse-supplies-health-metadata-and-service-date-test
  (let [medical-nfse (str "PREFEITURA DO MUNICIPIO DE EXEMPLO "
                          "Data e Hora de Emissão 02/02/2026 12:00:00 "
                          "NOTA FISCAL ELETRÔNICA DE SERVIÇOS - NFS-e "
                          "Identificador Nacional: 00000000000000000000000000000000000000000000000000 "
                          "PRESTADOR DE SERVIÇOS "
                          "CPF/CNPJ: 00.000.000/0001-00 "
                          "TOMADOR DE SERVIÇOS "
                          "Nome/Razão Social: CLIENTE EXEMPLO "
                          "CPF/CNPJ: 000.000.000-00 "
                          "DISCRIMINAÇÃO DE SERVIÇOS "
                          "CONSULTA MÉDICA HONORARIOS MÉDICOS - CONSULTA "
                          "Código do Serviço 00000 - Medicina e biomedicina.")]
    (is (match? {:fiscal-id "00000000000000000000000000000000000000000000000000"
                 :issuer-id "00000000000100"
                 :issued-on "2026-02-02"
                 :recipient-id "00000000000"
                 :category :health}
                (fiscal-document/read-fiscal-document medical-nfse health-terms)))))

(deftest health-book-description-does-not-make-a-medical-service-test
  (let [book-danfe (str "DANFE Documento Auxiliar "
                        "Chave de acesso 0000 0000 0000 0000 0000 0000 0000 0000 0000 0000 0000 "
                        "Destinatário/Remetente "
                        "Nome / Razão Social CNPJ / CPF Data de emissão "
                        "Cliente Exemplo 000.000.000-00 03/03/2026 "
                        "Itens da nota fiscal "
                        "Livro de primeiros socorros")]
    (is (= :shopping (:category (fiscal-document/read-fiscal-document book-danfe health-terms))))))

(deftest missing-tomador-tax-label-does-not-read-service-description-test
  (let [text (str "Data e Hora de Emissão 02/02/2026 "
                  "Identificador Nacional: 00000000000000000000000000000000000000000000000000 "
                  "TOMADOR DE SERVIÇOS Nome/Razão Social: CLIENTE EXEMPLO "
                  "DISCRIMINAÇÃO DE SERVIÇOS CPF/CNPJ: 00.000.000/0001-00 CONSULTA MÉDICA")]
    (is (nil? (fiscal-document/read-fiscal-document text health-terms)))))

(deftest medical-nfse-accepts-column-label-reading-order-test
  (let [pdfbox-text (str "Data e Hora de Emissão 02/02/2026 12:00:00 "
                         "Identificador Nacional: 00000000000000000000000000000000000000000000000000 "
                         "PRESTADOR DE SERVIÇOS "
                         "CPF/CNPJ: Inscrição Municipal: 00.000.000/0001-00 "
                         "TOMADOR DE SERVIÇOS "
                         "Nome/Razão Social: CPF/CNPJ: Inscrição Municipal: Endereço: "
                         "CLIENTE EXEMPLO 000.000.000-00 "
                         "CONSULTA MÉDICA")]
    (is (match? {:issuer-id "00000000000100"
                 :recipient-id "00000000000"
                 :category :health}
                (fiscal-document/read-fiscal-document pdfbox-text health-terms)))))

(deftest health-category-follows-the-configured-terms-test
  (let [text (str "Data e Hora de Emissão 02/02/2026 "
                  "Identificador Nacional: 00000000000000000000000000000000000000000000000000 "
                  "TOMADOR DE SERVIÇOS CPF/CNPJ: 000.000.000-00 "
                  "DISCRIMINAÇÃO DE SERVIÇOS SERVIÇO DE EXEMPLO ESPECIAL")]
    (doseq [[terms category] [[["Exemplo Especial"] :health]
                              [["consulta médica"] :shopping]
                              [nil :shopping]
                              [["" " "] :shopping]
                              [["" "Exemplo Especial"] :health]]]
      (is (= category (:category (fiscal-document/read-fiscal-document text terms)))
          (pr-str terms)))))

(deftest unrelated-pdf-text-is-not-a-fiscal-document-test
  (is (nil? (fiscal-document/read-fiscal-document
             "Monthly statement with no Brazilian fiscal identifiers or issue date."
             health-terms))))

(deftest a-recipient-printed-against-its-label-is-read-test
  (let [text (str "DANFE Documento Auxiliar "
                  "Chave de acesso 0000 0000 0000 0000 0000 0000 0000 0000 0000 0000 0000 "
                  "Destinatário/Remetente00.000.000/0001-00 Empresa Exemplo "
                  "Data de emissão 03/03/2026 "
                  "Itens da nota fiscal Descrição do produto/serviço")]
    (is (= "00000000000100" (:recipient-id (fiscal-document/read-fiscal-document text health-terms))))))

(deftest a-key-shaped-number-wins-over-an-earlier-checked-number-test
  (let [barcode "35260300000000000000000000000000000000000012"
        access-key "35260300000000000000550010000001231000000019"
        text (str "Código de barras " barcode " "
                  "Chave de acesso " access-key " "
                  "Destinatário/Remetente Cliente Exemplo 000.000.000-00 "
                  "Data de emissão 03/03/2026")]
    (is (= access-key (:fiscal-id (fiscal-document/read-fiscal-document text health-terms))))))
