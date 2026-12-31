(ns package-tracker.delivery-code-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is testing]]
            [package-tracker.logic.delivery-code :as delivery-code]))

(def ^:private locales
  (mapv #(assoc (edn/read-string (slurp (str "src/package_tracker/" % ".edn"))) :timezone "America/Sao_Paulo")
        ["en_us" "pt_br" "ja_jp" "es_es" "fr_fr" "de_de" "it_it"]))

(defn- code-in [body]
  (delivery-code/mailed-codes locales {:subject "Compra" :body body}))

(deftest a-mail-that-states-its-delivery-code-gives-that-code-test
  (doseq [[body codes]
          [["Rastrear pacote Sua senha de recebimento é 012345 Example Lamp Quantidade: 1" #{"012345"}]
           ["Sua senha de\nrecebimento é 012345." #{"012345"}]
           ["Sua senha de recebimento é 012345 para um pacote. Sua senha de recebimento é 543210 para o outro."
            #{"012345" "543210"}]
           [(str "Sua compra tem uma palavra-chave Example Lamp... Informe esta palavra ao entregador. "
                 "Palavra-chave: JARDIM Rastrear envio")
            #{"JARDIM"}]
           [(str "Diga a palavra-chave ao entregador para receber sua compra "
                 "Palavra-chave MAÇÃ Pelo valor da compra, apenas a pessoa")
            #{"MAÇÃ"}]
           ["Palavra-chave: MAC\u0327A\u0303 Rastrear envio" #{"MAÇÃ"}]]]
    (is (= codes (code-in body)) body)))

(deftest a-mail-without-a-stated-delivery-code-gives-none-test
  (doseq [body ["Diga a palavra-chave ao entregador para receber sua compra"
                "Sua compra tem uma palavra-chave CANETA AZUL Informe esta palavra ao entregador"
                "Sua senha de recebimento é 0123456"
                "Sua senha de recebimento é 012345ABC"
                "Palavra-chave: Confira no aplicativo"
                "Palavra-chave: Veja Mais"
                "Sua compra tem uma palavra-chave CANETA Informe esta palavra ao entregador"
                "Palavra-chave: CONSULTE O APLICATIVO para receber sua compra"
                "Palavra-chave: NÃO COMPARTILHE antes da entrega"
                "Palavra-chave: NÃO compartilhe antes da entrega"
                "Palavra-chave: USE somente no momento da entrega"
                "Palavra-chave: JARDIM123"
                "Palavra-chave: JARDIM-AZUL"
                (str "Palavra-chave: " (apply str (repeat 21 "A")))
                "Seu código de verificação para entrar na conta é 012345"
                "Código de segurança do cartão: 123"
                "Código de rastreio: AB123456789BR"
                "Pedido nº 701-0000000-0000001"
                ""]]
    (testing body
      (is (= #{} (code-in body))))))

(deftest a-cleared-mail-keeps-its-subject-and-body-apart-test
  (doseq [[subject body cleared-subject cleared-body]
          [["Palavra-chave:" "JARDIM. Até logo" "" ". Até logo"]
           ["Senha de recebimento é 012345 hoje" "Olá\nAté logo" "  hoje" "Olá\nAté logo"]
           ["Pacote 012345" "Sua senha de recebimento é 012345" "Pacote  " "Sua  "]
           ["Compra" "Sua senha de\nrecebimento é 012345. Até logo" "Compra" "Sua \n. Até logo"]]]
    (is (= {:subject cleared-subject :body cleared-body :message-id "1"}
           (delivery-code/without-codes locales {:subject subject :body body :message-id "1"}))))
  (testing "a mail without a code is not touched"
    (let [message {:subject "Compra\u200b" :body nil}]
      (is (= message (delivery-code/without-codes locales message))))))
