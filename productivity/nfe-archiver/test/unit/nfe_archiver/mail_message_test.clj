(ns nfe-archiver.mail-message-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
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
        naming-rules {:issuer-names {"00000000000100" "ExampleIssuer"}}]
    (is (= "ExampleIssuer"
           (:friendly-name (mail-message/name-fiscal-document document {} naming-rules))))))

(deftest subject-rule-names-a-purchase-from-mail-evidence-test
  (let [document {:fiscal-id "00000000000000000000000000000000000000000000"
                  :issuer-id "00000000000100"}
        message {:subject "Seu pedido de Example Gadget Deluxe foi faturado!"}
        naming-rules {:subject-names [{:pattern "Example Gadget" :name "ExampleGadget"}]}]
    (is (= "ExampleGadget"
           (:friendly-name (mail-message/name-fiscal-document document message naming-rules))))))

(deftest unnamed-document-falls-back-to-a-unique-fiscal-label-test
  (let [document {:fiscal-id "12345678901234567890123456789012345678901234"}]
    (is (= "NFe-12345678"
           (:friendly-name (mail-message/name-fiscal-document document {} {}))))))

(def ^:private canonical
  {:provider :proton
   :mailbox "All Mail"
   :envelope-id "41"
   :message-id "<synthetic-invoice@example.invalid>"
   :thread-id nil
   :sent-at "2026-03-03T10:00:00Z"
   :from {:name "Loja Exemplo" :email "loja@example.invalid"}
   :to [{:email "owner@example.invalid"}]
   :cc []
   :subject "Sua nota fiscal"
   :headers {"list-id" "<loja.example.invalid>"}
   :text "Segue a nota."
   :html "<p>Segue a nota.</p>"
   :body nil
   :parts [{:id "5" :role "attachment" :mime "application/pdf" :filename "nfe.pdf" :size 10}]})

(deftest fiscal-message-keeps-archive-fields-test
  (is (= {:provider :proton
          :envelope-id "41"
          :message-id "<synthetic-invoice@example.invalid>"
          :sent-at "2026-03-03T10:00:00Z"
          :from {:name "Loja Exemplo" :email "loja@example.invalid"}
          :subject "Sua nota fiscal"
          :text "Segue a nota."
          :html "<p>Segue a nota.</p>"
          :parts [{:id "5" :role "attachment" :mime "application/pdf" :filename "nfe.pdf" :size 10}]}
         (mail-message/fiscal-message canonical))))

(deftest fiscal-message-identity-fallback-test
  (is (= "proton:41" (:message-id (mail-message/fiscal-message (assoc canonical :message-id nil)))))
  (is (not= (:message-id (mail-message/fiscal-message (assoc canonical :message-id nil :provider :a/x)))
            (:message-id (mail-message/fiscal-message (assoc canonical :message-id nil :provider :b/x))))))

(deftest fiscal-candidate-test
  (is (true? (mail-message/fiscal-candidate? (mail-message/fiscal-message canonical))))
  (is (true? (mail-message/fiscal-candidate?
              {:parts [] :text "Nota https://nfe.sf.prefeitura.sp.gov.br/nfe.aspx?ccm=1&nf=2&cod=X"})))
  (is (false? (mail-message/fiscal-candidate?
               {:parts [{:id "2" :role "inline" :mime "application/pdf"}] :text "Newsletter"}))))

(deftest search-terms-look-at-the-sender-subject-and-body-test
  (is (= ["subject:nota"
          "from:\"Example Clinic\"" "subject:\"Example Clinic\"" "body:\"Example Clinic\""]
         (mail-message/search-queries ["subject:nota"] ["Example Clinic" " " ""])))
  (is (= ["subject:nota"] (mail-message/search-queries ["subject:nota"] nil)))
  (is (= ["from:\"nfe\"" "subject:\"nfe\"" "body:\"nfe\""]
         (mail-message/search-queries ["from:\"nfe\""] ["nfe"]))
      "a query listed twice runs once"))

(deftest public-queries-look-at-the-sender-as-well-as-the-content-test
  (let [queries (set (get-in (edn/read-string (slurp "config.edn")) [:mail :queries]))]
    (doseq [query ["from:nfe" "from:danfe" "from:nota" "subject:nfe" "body:nfe"]]
      (is (contains? queries query) query))))

(deftest a-search-term-that-would-break-its-quoting-is-refused-test
  (doseq [term ["say \"hi\"" "back\\slash"]]
    (is (= :invalid-search-term
           (try (mail-message/search-queries [] [term])
                (catch clojure.lang.ExceptionInfo failure (:reason (ex-data failure))))))))
