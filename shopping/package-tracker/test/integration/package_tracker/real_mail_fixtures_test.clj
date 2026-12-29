(ns package-tracker.real-mail-fixtures-test
  (:require [clojure.test :refer [deftest is]]
            [email-reader.logic.message :as message]
            [matcher-combinators.test :refer [match?]]
            [package-tracker.logic.mail :as mail]
            [package-tracker.plugin.config :as config]
            [package-tracker.plugin.tracking-store :as store]
            [package-tracker.logic.shipment :as shipment]))

(deftest sanitized-proton-fixtures-cover-brazilian-and-us-stores-test
  (let [settings (assoc-in (config/load-config! "config.edn") [:schedule :timezone] "UTC")
        locales (config/load-locales! settings)
        provider {:id :proton :mailbox "All Mail"}
        messages (store/read-messages! "test/fixtures/proton")
        shipments (mapv (fn [message]
                          (shipment/shipment-from-message
                           locales
                           (mail/tracker-message (message/canonical-message provider message message))))
                        messages)]
    (is (= 14 (count shipments)))
    (is (match? [{:merchant "Amazon.com.br"
                  :product-name "Livro de exemplo"
                  :order-id "702-0000000-0000000"
                  :status :shipped
                  :estimated-delivery "2026-01-02"}
                 {:merchant "Amazon.com"
                  :product-name "Books"
                  :order-id "112-0000000-0000000"
                  :status :shipped
                  :estimated-delivery "2026-01-15"}
                 {:merchant "DHL"
                  :carrier "DHL"
                  :tracking-code "1234567890"
                  :status nil
                  :sent-at "2026-01-02T23:30:00+01:00"}
                 {:merchant "FedEx Brasil"
                  :carrier "FedEx"
                  :tracking-code "123456789012"
                  :status :out-for-delivery
                  :sent-at "2026-01-02T20:30:00-06:00"}
                 {:merchant "GOFO"
                  :order-id nil
                  :tracking-code "GFUS00000000000000"
                  :status :out-for-delivery}
                 {:merchant "Melhor Rastreio"
                  :order-id nil
                  :carrier nil
                  :tracking-code "AB000000000BR"
                  :status :out-for-delivery
                  :estimated-delivery "2026-01-03"}
                 {:merchant "Shipito"
                  :carrier "Shipito"
                  :tracking-code "SHIPITOBR0000000"
                  :status :in-transit}
                 {:merchant "Exemplo Home Design"
                  :order-id "EXP0001"
                  :tracking-code nil
                  :status :delivered}
                 {:merchant "Loja Modelo"
                  :order-id "10001"
                  :tracking-code "LMBR0000000"
                  :status :in-transit}
                 {:merchant "Example Shop from JAPAN"
                  :order-id "10001"
                  :carrier "Global-e"
                  :tracking-code "1000000000"
                  :status :in-transit}
                 {:merchant "EXAMPLE GOODS"
                  :order-id "ABCD000001EF"
                  :carrier "FedEx"
                  :tracking-code "123456789012"
                  :status :in-transit}
                 {:merchant "Example Studio"
                  :order-id "1001"
                  :tracking-code nil
                  :status :order-confirmed}
                 {:merchant "Example Supplies"
                  :order-id "1000001"
                  :status :in-transit}
                 {:merchant "Example Studio"
                  :order-id "1001"
                  :carrier "YunExpress"
                  :tracking-code "YT1000000000000000"
                  :status nil}]
                shipments))))
