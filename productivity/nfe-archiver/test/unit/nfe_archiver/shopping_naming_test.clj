(ns nfe-archiver.shopping-naming-test
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [clojure.test :refer [are deftest is testing]]
            [matcher-combinators.test]
            [nfe-archiver.logic.fiscal-document :as fiscal-document]
            [nfe-archiver.logic.mail-message :as mail-message]))

(def access-key
  "A synthetic NF-e key: state 35, March 2026, issuer 00000000000100, invoice 123."
  "3526 0300 0000 0000 0100 5500 1000 0001 2310 0000 0008")

(def uppercase-danfe
  (str "RECEBEMOS DE EXEMPLO INDUSTRIA E COMERCIO DE PRODUTOS LTDA OS PRODUTOS\n"
       "DANFE CHAVE DE ACESSO " access-key "\n"
       "DESTINATÁRIO / REMETENTE\n"
       "NOME CNPJ/CPF 000.000.000-00 DATA DE EMISSÃO 07/03/2026\n"))

(deftest a-danfe-printed-in-capitals-is-read-test
  (is (= {:fiscal-id "35260300000000000100550010000001231000000008"
          :issuer-id "00000000000100"
          :issued-on "2026-03-07"
          :recipient-id "00000000000"
          :category :shopping
          :number "000123"
          :legal-name "EXEMPLO INDUSTRIA E COMERCIO DE PRODUTOS LTDA"}
         (fiscal-document/read-fiscal-document uppercase-danfe []))))

(deftest the-issue-date-agrees-with-the-month-in-the-access-key-test
  (testing "another date printed first, such as a due date, is not the issue date"
    (is (= "2026-03-07"
           (:issued-on (fiscal-document/read-fiscal-document
                        (str "DESTINATÁRIO/REMETENTE 000.000.000-00 VENCIMENTO 10/04/2026 "
                             "CHAVE " access-key " Protocolo 07/03/2026 10:00:00")
                        []))))))

(deftest the-only-cpf-is-the-recipient-when-no-section-holds-one-test
  (let [read-recipient (fn [extra]
                         (:recipient-id (fiscal-document/read-fiscal-document
                                         (str "CHAVE " access-key " CPF 000.000.000-00 " extra
                                              " DESTINATÁRIO Emissão 07/03/2026")
                                         [])))]
    (is (= "00000000000" (read-recipient "")))
    (is (= "00000000000" (read-recipient "CPF 000.000.000-00")))
    (is (nil? (read-recipient "CPF 123.456.789-00"))
        "two different people: do not guess")))

(deftest the-issuer-is-never-taken-for-the-recipient-test
  (testing "the text order can put the store's own CNPJ right after the recipient heading"
    (is (= "00000000000"
           (:recipient-id (fiscal-document/read-fiscal-document
                           (str "CPF 000.000.000-00 DESTINATÁRIO / REMETENTE "
                                "00.000.000/0001-00 CHAVE " access-key " Emissão 07/03/2026")
                           []))))))

(deftest a-bank-slip-barcode-is-not-an-access-key-test
  (let [barcode (apply str (repeat 44 "9"))
        unshaped (apply str (repeat 44 "0"))
        read-id (fn [digits]
                  (:fiscal-id (fiscal-document/read-fiscal-document
                               (str "Boleto " digits " CPF 000.000.000-00 Data de emissão 07/03/2026") [])))
        real (str/replace access-key " " "")]
    (is (nil? (read-id barcode)))
    (is (nil? (read-id unshaped)))
    (is (= real (read-id access-key)) "a key with a real state, month and model needs no label")
    (is (= unshaped (read-id (str "CHAVE DE ACESSO " unshaped))) "a labelled key is trusted")
    (is (nil? (read-id (str "Chave de acesso " barcode))) "but not with a wrong check digit")
    (is (= real (read-id (str (apply str (repeat 44 "1")) " " access-key)))
        "another number printed first does not hide the key")
    (is (= real (read-id (str "Chave de acesso " unshaped " " access-key)))
        "a shaped key wins over a labelled one")))

(deftest a-reissue-date-is-not-the-emission-date-test
  (let [issued (fn [dates]
                 (:issued-on (fiscal-document/read-fiscal-document
                              (str "DANFE " access-key " CPF 000.000.000-00 " dates) [])))]
    (is (= "2026-03-07" (issued "Reemissão 19/03/2026 Data de emissão 07/03/2026")))
    (is (= "2026-03-07" (issued "Reemissão em: 19/03/2026 Postagem 07/03/2026")))
    (is (nil? (issued "Reemissão 19/03/2026")))))

(deftest a-shared-billing-service-never-names-the-company-test
  (are [sender-name email expected] (= expected (mail-message/company-name nil {:name sender-name :email email}))
    "Bling" "nfe@bling.example" nil
    "Olist Envios" "contato@olist.example" nil
    "Loja Exemplo" "nfe@bling.example" "loja-exemplo"
    "Loja Exemplo" "loja@gmail.example" "loja-exemplo"
    "Olistica Solar" "contato@olistica.example" "olistica-solar"
    "Terra Nova" "contato@terranova.example" "terra-nova"))

(deftest health-terms-match-whole-words-ignoring-case-and-accents-test
  (let [category (fn [printed terms]
                   (:category (fiscal-document/read-fiscal-document
                               (str "DESTINATÁRIO/REMETENTE 000.000.000-00 CHAVE " access-key
                                    " Emissão 07/03/2026 " printed)
                               terms)))]
    (are [printed terms expected] (= expected (category printed terms))
      "FARMÁCIA EXEMPLO" ["farmacia"] :health
      "LABORATORIO EXEMPLO" ["laboratório"] :health
      "REDE DE DROGARIAS" ["drogaria"] :health
      "CLINICAMENTE TESTADO" ["clinica"] :shopping
      "POLICLINICA" ["clinica"] :shopping
      "RADIOLOGIA" ["radiolog*"] :health
      "RADIOLOGIA" ["radiolog"] :shopping
      "SERVIÇOS  MÉDICOS" ["serviços médicos"] :health
      "QUALQUER TEXTO" ["*" " "] :shopping)))

(deftest public-health-terms-cover-pharmacies-laboratories-and-clinics-test
  (let [terms (set (get-in (edn/read-string (slurp "config.edn")) [:classification :health-terms]))]
    (are [term] (contains? terms term)
      "farmacia" "drogaria" "laboratorio" "clinica")))

(deftest a-national-service-invoice-takes-issuer-and-number-from-its-identifier-test
  (is (match? {:issuer-id "00000000000100" :number "000099" :issued-on "2026-03-07"}
              (fiscal-document/read-fiscal-document
               (str "Data e Hora de Emissão 07/03/2026 "
                    "Identificador Nacional: 35503081200000000000100000000000009926030000000000 "
                    "TOMADOR DE SERVIÇOS CPF/CNPJ: 000.000.000-00")
               []))))

(deftest a-sao-paulo-service-invoice-names-the-provider-below-its-tax-id-test
  (let [read-name (fn [provider-block]
                    (:legal-name (fiscal-document/read-fiscal-document
                                  (str "Data e Hora de Emissão 07/03/2026\n"
                                       "Identificador Nacional: 35503081200000000000100000000000009926030000000000\n"
                                       "PRESTADOR DE SERVIÇOS\n" provider-block
                                       "TOMADOR DE SERVIÇOS\nCPF/CNPJ: 000.000.000-00\n")
                                  [])))]
    (is (= "FARMACIA EXEMPLO LTDA"
           (read-name (str "CPF/CNPJ: Inscrição Municipal:\nNome/Razão Social:\nEndereço:\n"
                           "00.000.000/0001-00 0.000.000-0\nFARMACIA EXEMPLO LTDA\n"))))
    (is (= "OFICINA EXEMPLO"
           (read-name "Nome/Razão Social: OFICINA EXEMPLO Endereço: Rua Um\n")))
    (is (nil? (read-name "Nome/Razão Social:\nEndereço:\nInscrição Municipal:\n"))
        "a label is never taken for a name")))

(deftest the-company-name-is-the-shortest-recognisable-one-test
  (are [legal-name sender company] (= company (mail-message/company-name legal-name sender))
    "EXEMPLO INDUSTRIA E COMERCIO DE PRODUTOS LTDA" nil "exemplo"
    "Editora Exemplo Alves Ltda. - Internet" nil "editora-exemplo-alves"
    "Jogos Exemplo Comércio Ltda ME (Jogos & Cia)" nil "jogos-cia"
    "Casa Chá S.A." nil "casa-cha"
    "Comércio de Chás Exemplo" nil "comercio-de-chas"
    nil {:name "LIVRARIA EXEMPLO" :email "a@livraria.example"} "livraria-exemplo"
    nil {:name "Focus NFe" :email "a@loja.example"} "loja"
    nil {:name "Linx Fiscal Flow" :email "a@linx.com.br"} nil ; public-scan: allow
    nil [{:email "a@outlook.com"}] nil ; public-scan: allow
    nil {:name "../../etc" :email nil} "etc"
    nil [{:name "Livraria Exemplo" :email "a@livraria.example"}] "livraria-exemplo"
    nil {:name "Nota Fiscal" :email "nfe@loja.olist.example"} nil
    nil nil nil))

(deftest a-shopping-path-says-when-who-and-which-invoice-test
  (let [document {:issued-on "2026-03-07" :recipient-id "00000000000" :category :shopping
                  :number "000123" :friendly-name "exemplo"}]
    (are [changes path] (= path (fiscal-document/archive-path "Invoices" (merge document changes)))
      {} "Invoices/2026/shopping/00000000000-NFe-Mar-07-exemplo-000123-nfe.pdf"
      {:friendly-name nil} "Invoices/2026/shopping/00000000000-NFe-Mar-07-000123-nfe.pdf"
      {:number nil} "Invoices/2026/shopping/00000000000-NFe-Mar-07-exemplo-nfe.pdf"
      {:category :health :friendly-name "ExampleIssuer"}
      "Invoices/2026/health/00000000000-NFe-Mar-07-ExampleIssuer-000123-nfe.pdf")))

(deftest configured-names-win-over-the-inferred-company-test
  (let [document {:issuer-id "00000000000100" :legal-name "EXEMPLO COMERCIO LTDA"}
        named (fn [rules] (:friendly-name (mail-message/name-fiscal-document
                                           document {:subject "Pedido Gadget"} rules)))]
    (is (= "exemplo" (named {})))
    (is (= "ExampleGadget" (named {:subject-names [{:pattern "Gadget" :name "ExampleGadget"}]})))
    (is (= "ExampleIssuer" (named {:issuer-names {"00000000000100" "ExampleIssuer"}})))))
