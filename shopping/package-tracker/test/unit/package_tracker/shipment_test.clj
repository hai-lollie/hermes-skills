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

(deftest shipping-update-identifies-yunexpress-without-inventing-status-test
  (is (match? {:merchant "By Coquette"
               :order-id "1001"
               :carrier "YunExpress"
               :tracking-code "YT1000000000000000"
               :status nil}
              (shipment/shipment-from-message
               locales
               {:provider :proton
                :message-id "synthetic-yunexpress-shipping-update"
                :subject "Your shipping status has been updated"
                :from {:name "By Coquette" :email "store@example.invalid"}
                :body (str "ORDER #1001\n"
                           "The following items have been updated with new shipping information.\n"
                           "View your order\n"
                           "Track order with shop\n"
                           "YunExpress tracking number: YT1000000000000000")}))))

(deftest portuguese-order-confirmation-keeps-store-and-pre-shipment-status-test
  (is (match? {:merchant "Loja Exemplo"
               :order-id "10001"
               :status :order-confirmed}
              (shipment/shipment-from-message locales
                                              {:provider :proton
                                               :message-id "synthetic-store-confirmation"
                                               :subject "O seu pedido foi confirmado (n.º 10001)"
                                               :from {:name "Loja Exemplo" :email "orders@example.test"}
                                               :body (str "Pedido\nn.º\n10001\n"
                                                          "Resumo do pedido\n"
                                                          "Produto Exemplo\n"
                                                          "Esse email foi enviado como uma notificação desse site.")}))))

(deftest later-portuguese-shipping-event-takes-precedence-over-confirmation-test
  (let [message {:provider :proton
                 :message-id "confirmation-then-shipping"
                 :subject "Seu pedido foi confirmado"
                 :from {:name "Loja Exemplo" :email "orders@example.test"}
                 :body "Seu pedido foi confirmado\nSeu pedido foi enviado"}]
    (is (= :shipped (:status (shipment/shipment-from-message locales message))))))

(deftest genuine-portuguese-shipment-precedes-automated-footer-test
  (let [sentence "Seu pedido foi enviado; este e-mail foi enviado automaticamente."]
    (is (= :shipped
           (:status (shipment/shipment-from-message locales
                                                    {:subject sentence :body sentence}))))))

(deftest genuine-portuguese-shipment-precedes-buyer-protection-text-test
  (let [sentence "Seu pedido foi enviado; se sua compra não foi enviada, abra uma disputa."]
    (is (= :shipped
           (:status (shipment/shipment-from-message locales
                                                    {:subject sentence :body sentence}))))))

(deftest payment-acknowledgement-is-not-a-shipment-test
  (is (nil? (shipment/shipment-from-message locales
                                            {:provider :gmail
                                             :message-id "message-2"
                                             :subject "AmiAmi: Payment Acknowledgment (100000001)"
                                             :body "We have confirmed your payment. Order Number: 100000001"}))))

(deftest future-shipping-payment-request-is-not-a-shipment-test
  (is (nil? (shipment/shipment-from-message locales
                                            {:provider :gmail
                                             :message-id "synthetic-payment-request"
                                             :subject "AmiAmi: Payment Request (100000001)"
                                             :body (str "Your order will be shipped upon payment confirmation. "
                                                        "Order Number: 100000001. Shipping method: EMS")}))))

(deftest paypal-payment-receipt-is-not-a-shipment-test
  (is (nil? (shipment/shipment-from-message locales
                                            {:provider :proton
                                             :message-id "synthetic-paypal-receipt"
                                             :subject "Recibo de pagamento do PayPal"
                                             :from {:name "service@paypal.com.br" :email "service@paypal.com.br"}
                                             :body (str "Vendedor\n"
                                                        "Loja Exemplo\n"
                                                        "Este e-mail foi enviado por um sistema automático.\n"
                                                        "Se sua compra não foi enviada, ela pode estar coberta pela proteção ao comprador.\n"
                                                        "Se este pagamento se refere a um produto que você comprou e não recebeu, "
                                                        "sua compra pode ser elegível.")}))))

(deftest automated-order-footer-is-not-a-shipment-test
  (is (nil? (shipment/shipment-from-message locales
                                            {:provider :proton
                                             :message-id "synthetic-automated-order-footer"
                                             :subject "Recibo de pagamento do PayPal"
                                             :from {:name "service@paypal.com.br" :email "service@paypal.com.br"}
                                             :body (str "Vendedor\n"
                                                        "Loja Exemplo\n"
                                                        "Pedido 10001: este e-mail foi enviado automaticamente.")}))))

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

(deftest marketing-release-date-alone-is-not-a-shipment-test
  (is (nil? (shipment/shipment-from-message
             locales
             {:provider :proton
              :message-id "synthetic-marketing-release"
              :subject "The Classical Heroine Story Begins"
              :from {:name "axes femme from JAPAN" :email "news@example.test"}
              :body (str "Make a wish and mark your calendar for December 12, 12:00PM JST. "
                         "A frilly jumper skirt and ribbon headdress are arriving soon. "
                         "December 12, 2026 at 12:00 PM JST. Set your reminder now.")}))))

(deftest english-and-portuguese-delivery-milestones-are-normalized-test
  (doseq [[sentence expected-status]
          [["Your package was delivered" :delivered]
           ["Saiu para entrega" :out-for-delivery]
           ["Delivery exception: delayed" :delayed]
           ["Entrega do pacote atrasada" :delayed]
           ["Delivery exception: address problem" :exception]
           ["Shipping label created" :label-created]
           ["Seu pedido foi enviado" :shipped]
           ["Objeto entregue" :delivered]]]
    (is (= expected-status
           (:status (shipment/shipment-from-message locales
                                                    {:provider :test
                                                     :message-id expected-status
                                                     :subject sentence
                                                     :body sentence})))
        (str "delivery milestone in " (pr-str sentence)))))

(deftest marketplace-progress-labels-are-not-delivery-events-test
  (is (match? {:order-id "701-0000000-0000001"
               :status :shipped}
              (shipment/shipment-from-message
               locales
               {:provider :proton
                :message-id "synthetic-marketplace-progress"
                :subject "Enviado: Produto Exemplo"
                :from {:name "Amazon.com.br" :email "shipment-tracking@amazon.com.br"}
                :body (str "Seu pacote foi enviado! "
                           "Pedido feito Enviado Saiu para entrega Entregue Chega em 23 dezembro "
                           "Pedido nº 701-0000000-0000001")}))))

(deftest amazon-progress-labels-alone-are-not-a-delivery-event-test
  (is (nil? (shipment/shipment-from-message
             locales
             {:provider :proton
              :message-id "synthetic-amazon-estimate"
              :subject "Delivery estimate update: Example Books"
              :sent-at "2026-12-17T23:44:23Z"
              :from {:name "Amazon.com" :email "no-reply@amazon.com"}
              :body (str "Delivery Estimate Update\n"
                         "We have received new release date information related to the order.\n"
                         "Ordered Shipped Out for delivery Delivered\n"
                         "Now Arriving Thursday, February 18, 2027\n"
                         "1 item: Example Books\n"
                         "Order # 112-0000000-0000001")}))))

(deftest product-names-come-from-shipment-subjects-and-order-summaries-test
  (doseq [[subject body expected-product]
          [["Enviado: \"Produto Exemplo\""
            "Seu pacote foi enviado"
            "Produto Exemplo"]
           ["Shipped 2 items: Example Books"
            "Your package was shipped"
            "Example Books"]
           ["Possível problema de entrega: Produto Exemplo"
            "Problema na entrega. O pacote foi danificado e será devolvido."
            "Produto Exemplo"]
           ["O seu pedido foi confirmado (n.º 10001)"
            "Pedido n.º 10001\nResumo do pedido\nProduto Exemplo\nEsse email foi enviado automaticamente."
            "Produto Exemplo"]]]
    (is (match? {:product-name expected-product}
                (shipment/shipment-from-message locales
                                                {:provider :test
                                                 :message-id expected-product
                                                 :subject subject
                                                 :body body}))
        (str "product name in " (pr-str subject)))))

(deftest shipping-status-and-footer-text-are-not-product-names-test
  (doseq [[subject body]
          [["Shipped: Your package was shipped"
            "Your package was shipped"]
           ["O seu pedido foi confirmado (n.º 10001)"
            "Pedido n.º 10001\nResumo do pedido\nEsse email foi enviado automaticamente."]]]
    (is (nil? (:product-name
               (shipment/shipment-from-message locales
                                               {:provider :test
                                                :message-id subject
                                                :subject subject
                                                :body body})))
        (pr-str subject))))

(deftest damaged-parcels-returning-to-sender-have-a-specific-status-test
  (doseq [sentence ["O pacote foi danificado e será devolvido"
                    "The package was damaged and will be returned"]]
    (is (= :damaged-return
           (:status (shipment/shipment-from-message locales
                                                    {:provider :test
                                                     :message-id sentence
                                                     :subject sentence
                                                     :body sentence})))
        (pr-str sentence))))

(deftest correios-return-to-sender-has-a-specific-status-test
  (let [sentence "Pacote: Objeto saiu para entrega ao remetente"]
    (is (= :return-to-sender
           (:status (shipment/shipment-from-message
                     locales
                     {:subject sentence :body sentence :message-id sentence}))))))

(deftest correios-unanswered-delivery-is-a-recipient-unavailable-test
  (let [sentence "Pacote: Objeto não entregue - carteiro não atendido"]
    (is (= :recipient-unavailable
           (:status (shipment/shipment-from-message
                     locales
                     {:subject sentence :body sentence :message-id sentence}))))))

(deftest correios-negated-delivery-is-a-delivery-attempt-test
  (let [sentence "Pacote: Objeto não foi entregue"]
    (is (= :delivery-attempt
           (:status (shipment/shipment-from-message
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

(deftest portuguese-shipping-update-extracts-carrier-and-delivery-deadline-test
  (is (match? {:order-id "s1000000shk-01"
               :carrier "EXCARGO SP"
               :status :shipped
               :estimated-delivery "2026-12-18"}
              (shipment/shipment-from-message
               locales
               {:provider :proton
                :message-id "synthetic-shipping-update"
                :subject "Envio atualizado: PEDIDO ENVIADO."
                :from {:name "Loja Exemplo" :email "orders@example.test"}
                :body (str "Referente ao pedido #s1000000shk-01\n"
                           "PEDIDO ENVIADO\n"
                           "Transporte via EXCARGO SP\n"
                           "Pacote\nNormal\nAté 18/12/2026\n"
                           "Aviso: em breve a transportadora começará a informar o andamento da entrega.")}))))
