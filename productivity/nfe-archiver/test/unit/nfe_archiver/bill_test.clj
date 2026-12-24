(ns nfe-archiver.bill-test
  (:require [clojure.test :refer [are deftest is testing]]
            [matcher-combinators.test]
            [nfe-archiver.logic.bill :as bill]))

(def gas-rule {:company "gas-exemplo" :category "utility-bills"})

(def gas-bill
  (str "Nota Fiscal / Conta Gás\n"
       "Vencimento Mês de Referência\n"
       "jan/2000 01.01.2000 1,23\n"
       "CPF/CNPJ: 000.000.000-00\n"
       "Débito automático programado\n"))

(def arrived "2026-03-10T11:00:00Z")

(deftest a-bill-is-filed-by-its-arrival-date-holder-and-sender-rule-test
  (is (match? {:fiscal-id #"bill-[0-9a-f]{32}"
               :issued-on "2026-03-10"
               :recipient-id "00000000000"
               :category :utility-bills
               :friendly-name "gas-exemplo"}
              (bill/read-bill gas-bill gas-rule nil arrived))))

(deftest the-same-bill-keeps-its-identity-and-another-bill-gets-its-own-test
  (let [id (fn [text] (:fiscal-id (bill/read-bill text gas-rule nil arrived)))]
    (is (= (id gas-bill) (id (str "  " gas-bill "\n\n"))) "spacing does not matter")
    (is (not= (id gas-bill) (id (str gas-bill "Linha 2\n"))))))

(deftest a-bill-without-a-printed-cpf-belongs-to-the-configured-owner-test
  (let [phone-bill "VENCIMENTO VALOR A PAGAR\n01/01/2000 1,23\n"]
    (is (= "00000000000"
           (:recipient-id (bill/read-bill phone-bill gas-rule "000.000.000-00" arrived))))
    (is (nil? (bill/read-bill phone-bill gas-rule nil arrived)))))

(deftest a-document-that-asks-for-no-payment-is-not-a-bill-test
  (are [text] (nil? (bill/read-bill text gas-rule "00000000000" arrived))
    "Condições gerais de fornecimento, vencimento 01/01/2000"
    "Vencimento a definir, total a pagar 1,23"
    "Renda fixa: vencimento 01/01/2000, taxa de emissão"
    "Oferta: pague depois. Vencimento 01/01/2000")
  (are [wording] (bill/bill-like? (str "Vencimento 01/01/2000 " wording))
    "TOTAL A PAGAR" "Valor a pagar" "Total desta fatura" "Total da fatura"
    "DÉBITO AUTOMÁTICO" "Boleto" "linha digitável" "Código de barras" "Valor do documento"
    "Pague em qualquer banco" "Pague até o vencimento" "Pague sua fatura" "Pagamento mínimo")
  (is (bill/bill-like? (str "Total a pagar. Vencimento " (apply str (repeat 900 "x")) " 01/01/2000"))
      "some layouts print the date far below its heading")
  (is (not (bill/bill-like? (str "Total a pagar. Vencimento " (apply str (repeat 3000 "x")) " 01/01/2000"))))
  (is (not (bill/bill-like? "Total a pagar, sem data"))))

(deftest an-excluded-document-is-dropped-however-it-is-written-test
  (let [exclusions ["nota de negociação" "informe de rendimentos" ""]]
    (are [text subject expected] (= expected (bill/excluded? text subject exclusions []))
      "NOTA DE NEGOCIACAO boleto" "x" true
      "boleto" "Nota de Negociação – Renda Fixa" true
      "Informe de   Rendimentos 2026" nil true
      "Fatura com contrato" "Sua fatura" false)
    (is (false? (bill/excluded? "Nota de Negociação" "x" nil nil)))))

(deftest a-bill-date-is-the-arrival-day-in-brazil-test
  (testing "mail stamped early in UTC still arrived the evening before"
    (let [issued (fn [arrived-at] (:issued-on (bill/read-bill gas-bill gas-rule nil arrived-at)))]
      (is (= "2026-03-09" (issued "2026-03-10T01:30:00Z")))
      (is (= "2026-03-10" (issued "2026-03-10T03:00:00Z")))
      (is (nil? (issued nil))))))

(deftest a-category-or-company-that-is-not-a-plain-folder-name-is-refused-test
  (testing "a rule can never steer a file outside its year folder"
    (doseq [rule [{:company "gas" :category "../outside"}
                  {:company "gas" :category "a/b"}
                  {:company "gas" :category ""}
                  {:company "../x" :category "utility-bills"}
                  {:category "utility-bills"}]]
      (is (= :invalid-bill-rule
             (try (bill/read-bill gas-bill rule nil arrived)
                  (catch clojure.lang.ExceptionInfo failure (:reason (ex-data failure)))))
          (pr-str rule)))))

(deftest a-sender-rule-matches-its-domain-and-subdomains-only-test
  (let [rules {"gas.example" :rule}]
    (are [sender expected] (= expected (bill/sender-rule rules sender))
      {:email "conta@gas.example"} :rule
      {:email "conta@MAIL.Gas.Example"} :rule
      [{:email "conta@gas.example"}] :rule
      {:email "conta@notgas.example"} nil
      {:email "conta@gas.example.invalid"} nil
      {:email nil} nil
      nil nil)))

(deftest the-most-specific-domain-rule-wins-test
  (let [rules (into {} (for [domain ["example" "gas.example" "mail.gas.example"]] [domain domain]))]
    (are [email expected] (= expected (bill/sender-rule rules {:email email}))
      "a@mail.gas.example" "mail.gas.example"
      "a@eu.mail.gas.example" "mail.gas.example"
      "a@gas.example" "gas.example"
      "a@other.example" "example")))

(deftest each-company-has-its-own-bills-test
  (let [id (fn [company] (:fiscal-id (bill/read-bill gas-bill (assoc gas-rule :company company) nil arrived)))]
    (is (= (id "gas-exemplo") (id "gas-exemplo")))
    (is (not= (id "gas-exemplo") (id "outra-exemplo")) "headings drawn as images leave equal text")))

(deftest a-due-date-is-not-borrowed-from-elsewhere-test
  (are [text expected] (= expected (bill/bill-like? (str "Total a pagar 1,23. " text)))
    "Vencimento: a definir. Data de emissão 01/01/2000" false
    "Vencimento a definir 01/01/2000" false
    "Vencimento da próxima, ver Data da Emissao: 01/01/2000" false
    "Vencimento consulte o portal. Emissão 01/01/2000" false
    "Vencimento: a definir. Novo vencimento 01/01/2000" true
    "Vencimento Data de emissão Valor deste mês 01/01/2000" true
    "Vencimento Data de emissão\n01/01/2000 01/01/2000" true))

(deftest a-paid-slip-is-named-by-its-subject-not-by-a-mention-inside-test
  (let [paid ["boleto pago" "fatura quitada"]]
    (is (bill/excluded? "boleto" "Seu boleto pago" [] paid))
    (is (bill/excluded? "boleto" "Fatura quitada" nil paid))
    (is (not (bill/excluded? "Fatura anterior: boleto pago. Total a pagar" "Sua fatura" [] paid)))
    (is (bill/excluded? "Informe de rendimentos" "Sua fatura" ["informe de rendimentos"] paid))))

(deftest an-unformatted-cpf-after-its-label-names-the-holder-test
  (let [holder (fn [printed]
                 (:recipient-id (bill/read-bill (str "Vencimento 01/01/2000 boleto " printed)
                                                gas-rule "123.456.789-00" arrived)))]
    (are [printed expected] (= expected (holder printed))
      "CPF 00000000000" "00000000000"
      "CPF/CNPJ: 00000000000" "00000000000"
      "CPF: 000.000.000-00 CPF 00000000000" "00000000000"
      "CPF 00000000000000" "12345678900"
      "Protocolo 00000000000" "12345678900")))
