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
   Cliente Exemplo 000.000.000-00 07/12/2026
   Itens da nota fiscal
   Código Descrição do produto/serviço
   PROD1 Produto Exemplo")

(deftest shopping-danfe-supplies-archive-metadata-test
  (is (match? {:fiscal-id "00000000000000000000000000000000000000000000"
               :issued-on "2026-12-07"
               :recipient-id "00000000000"
               :category :shopping}
              (fiscal-document/read-fiscal-document shopping-danfe))))
