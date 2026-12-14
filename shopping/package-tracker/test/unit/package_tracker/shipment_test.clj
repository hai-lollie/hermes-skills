(ns package-tracker.shipment-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [package-tracker.plugin.config :as config]
            [package-tracker.logic.shipment :as shipment]))

(def ^:private locales
  (config/load-locales! (config/load-config! "config.edn")))

(deftest shipping-notification-identifies-parcel-test
  (let [message {:provider :gmail
                 :mailbox "All Mail"
                 :message-id "message-1"
                 :subject "AmiAmi: Shipping Notification (100000001)"
                 :sent-at "2026-11-27T14:42:34+09:00"
                 :from {:email "e_support@amiami.com"}
                 :body (str "We have confirmed your payment and shipped the following order.\n"
                            "Your parcel's registration number: EM123456789JP\n"
                            "Order Number: 100000001\n"
                            "Shipping method: EMS\n")}]
    (is (match? {:merchant "AmiAmi"
                 :order-id "100000001"
                 :carrier "EMS"
                 :tracking-code "EM123456789JP"
                 :status :shipped
                 :source {:provider :gmail :message-id "message-1"}}
                (shipment/shipment-from-message locales message)))))

(deftest confirmed-order-is-a-pre-shipment-update-test
  (is (match? {:merchant "By Coquette"
               :order-id "1001"
               :status :order-confirmed}
              (shipment/shipment-from-message locales
                                              {:provider :proton
                                               :message-id "confirmed-order"
                                               :subject "Order #1001 confirmed"
                                               :from {:name "By Coquette"}
                                               :body "Thank you for your order!"}))))

(deftest payment-acknowledgement-is-not-a-shipment-test
  (is (nil? (shipment/shipment-from-message locales
                                            {:provider :gmail
                                             :message-id "message-2"
                                             :subject "AmiAmi: Payment Acknowledgment (100000001)"
                                             :body "We have confirmed your payment. Order Number: 100000001"}))))

(deftest software-release-announcement-is-not-a-shipment-test
  (is (nil? (shipment/shipment-from-message locales
                                            {:provider :proton
                                             :message-id "linear-announcement"
                                             :subject "Introducing the new Linear"
                                             :from {:name "Karri Saarinen" :email "karri@updates.linear.app"}
                                             :body "A new generation of agents has shipped code for you. Read the new features."}))))

(deftest portuguese-delivery-attempt-uses-sender-as-merchant-test
  (is (match? {:merchant "Amazon.com.br"
               :status :delivery-attempt
               :source {:provider :proton :message-id "message-3"}}
              (shipment/shipment-from-message locales
                                              {:provider :proton
                                               :message-id "message-3"
                                               :subject "Tentativa de entrega: Produto"
                                               :from {:name "Amazon.com.br" :email "order-update@amazon.com.br"}
                                               :body "Não conseguimos entregar seu pacote hoje."}))))

(deftest carrier-domain-and-air-waybill-identify-shipment-test
  (is (match? {:merchant "DHL"
               :carrier "DHL"
               :tracking-code "1234567890"
               :status :in-transit}
              (shipment/shipment-from-message locales
                                              {:provider :proton
                                               :message-id "message-4"
                                               :subject "AWB 1234567890 - Status da remessa"
                                               :from {:email "faleconosco.br@dhl.com"}
                                               :body "A remessa está em trânsito."}))))

(deftest delivery-estimates-become-iso-dates-test
  (doseq [[sentence expected-date]
          [["Estimated delivery: December 15, 2026" "2026-12-15"]
           ["Previsão de entrega: 18/12/2026" "2026-12-18"]
           ["Entrega prevista para 20 de dezembro de 2026" "2026-12-20"]]]
    (is (match? {:estimated-delivery expected-date}
                (shipment/shipment-from-message locales
                                                {:provider :test
                                                 :message-id expected-date
                                                 :subject "Shipped: Books"
                                                 :from {:name "Bookstore" :email "orders@example.test"}
                                                 :body (str "Your order shipped. " sentence)}))
        (str "delivery estimate in " (pr-str sentence)))))

(deftest english-and-portuguese-delivery-milestones-are-normalized-test
  (doseq [[sentence expected-status]
          [["Your package was delivered" :delivered]
           ["Saiu para entrega" :out-for-delivery]
           ["Delivery exception: delayed" :exception]
           ["Shipping label created" :label-created]
           ["Seu pedido foi enviado" :shipped]]]
    (is (= expected-status
           (:status (shipment/shipment-from-message locales
                                                    {:provider :test
                                                     :message-id expected-status
                                                     :subject sentence
                                                     :body sentence})))
        (str "delivery milestone in " (pr-str sentence)))))

(deftest correios-return-to-sender-is-an-exception-test
  (let [sentence "Pacote: Objeto saiu para entrega ao remetente"]
    (is (= :exception
           (:status (shipment/shipment-from-message
                     locales
                     {:subject sentence :body sentence :message-id sentence}))))))

(deftest correios-unanswered-delivery-is-a-delivery-attempt-test
  (let [sentence "Pacote: Objeto não entregue - carteiro não atendido"]
    (is (= :delivery-attempt
           (:status (shipment/shipment-from-message
                     locales
                     {:subject sentence :body sentence :message-id sentence}))))))

(deftest correios-recipient-out-for-delivery-test
  (let [sentence "Pacote: Objeto saiu para entrega ao destinatário"]
    (is (= :out-for-delivery
           (:status (shipment/shipment-from-message
                     locales
                     {:subject sentence :body sentence :message-id sentence}))))))

(deftest correios-recipient-delivery-is-delivered-test
  (let [sentence "Pacote: Objeto entregue ao destinatário"]
    (is (= :delivered
           (:status (shipment/shipment-from-message
                     locales
                     {:subject sentence :body sentence :message-id sentence}))))))

(deftest correios-pending-delivery-is-not-a-delivery-attempt-test
  (let [sentence "Pacote: Objeto ainda não entregue"]
    (is (nil? (:status (shipment/shipment-from-message
                        locales
                        {:subject sentence :body sentence :message-id sentence}))))))

(deftest correios-conditional-delivery-is-not-a-delivery-attempt-test
  (let [sentence "Pacote: Caso não entregue, aguarde"]
    (is (nil? (:status (shipment/shipment-from-message
                        locales
                        {:subject sentence :body sentence :message-id sentence}))))))

(deftest invalid-delivery-estimate-is-omitted-test
  (is (nil? (:estimated-delivery
             (shipment/shipment-from-message locales
                                             {:provider :test
                                              :message-id "invalid-date"
                                              :subject "Seu pedido foi enviado"
                                              :body "Previsão de entrega: 99/99/2026"})))))

(deftest portuguese-tracking-labels-identify-order-and-carrier-test
  (is (match? {:order-id "1001"
               :carrier "Correios"
               :tracking-code "ME123A4BC56BR"
               :status :in-transit}
              (shipment/shipment-from-message locales
                                              {:provider :proton
                                               :message-id "message-5"
                                               :subject "Código de Rastreio adicionado no pedido #1001"
                                               :from {:name "Hobby Store" :email "orders@example.test"}
                                               :body "Código de rastreio: ME123A4BC56BR\nTransportadora: Correios\nObjeto em trânsito."}))))

(deftest awaiting-a-delivery-attempt-is-not-a-failed-delivery-test
  (is (nil? (:status
             (shipment/shipment-from-message locales
                                             {:provider :proton
                                              :message-id "message-awaiting-attempt"
                                              :subject "AWB 1234567890 - Status da remessa"
                                              :from {:email "faleconosco.br@dhl.com"}
                                              :body "Aguarde a tentativa de entrega nesta mesma data em horário comercial."})))))
