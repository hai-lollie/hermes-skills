(ns package-tracker.shipment-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test :refer [match?]]
            [package-tracker.plugin.config :as config]
            [package-tracker.logic.shipment :as shipment]))

(def ^:private locales
  (config/load-locales! (assoc-in (config/load-config! "config.edn") [:schedule :timezone] "UTC")))

(deftest shipping-notification-identifies-parcel-test
  (let [message {:provider :gmail
                 :mailbox "All Mail"
                 :message-id "message-1"
                 :subject "ExampleHobby: Shipping Notification (100000001)"
                 :sent-at "2026-01-02T14:30:00+09:00"
                 :from {:email "support@example.invalid"}
                 :body (str "We have confirmed your payment and shipped the following order.\n"
                            "Your parcel's registration number: EM123456789JP\n"
                            "Order Number: 100000001\n"
                            "Shipping method: EMS\n")}]
    (is (match? {:merchant "ExampleHobby"
                 :order-id "100000001"
                 :carrier "EMS"
                 :tracking-code "EM123456789JP"
                 :status :shipped
                 :source {:provider :gmail :message-id "message-1"}}
                (shipment/shipment-from-message locales message)))))

(deftest confirmed-order-is-a-pre-shipment-update-test
  (is (match? {:merchant "Example Studio"
               :order-id "1001"
               :status :order-confirmed}
              (shipment/shipment-from-message locales
                                              {:provider :proton
                                               :message-id "confirmed-order"
                                               :subject "Order #1001 confirmed"
                                               :from {:name "Example Studio"}
                                               :body "Thank you for your order!"}))))

(deftest shipping-update-identifies-yunexpress-without-inventing-status-test
  (is (match? {:merchant "Example Studio"
               :order-id "1001"
               :carrier "YunExpress"
               :tracking-code "YT1000000000000000"
               :status nil}
              (shipment/shipment-from-message
               locales
               {:provider :proton
                :message-id "synthetic-yunexpress-shipping-update"
                :subject "Your shipping status has been updated"
                :from {:name "Example Studio" :email "store@example.invalid"}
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
                                             :subject "ExampleHobby: Payment Acknowledgment (100000001)"
                                             :body "We have confirmed your payment. Order Number: 100000001"}))))

(deftest future-shipping-payment-request-is-not-a-shipment-test
  (is (nil? (shipment/shipment-from-message locales
                                            {:provider :gmail
                                             :message-id "synthetic-payment-request"
                                             :subject "ExampleHobby: Payment Request (100000001)"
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
                                             :message-id "synthetic-software-announcement"
                                             :subject "Introducing the new Example App"
                                             :from {:name "Example Founder" :email "news@example.invalid"}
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
              :subject "The Example Collection Begins"
              :from {:name "Example Shop from JAPAN" :email "news@example.test"}
              :body (str "Make a wish and mark your calendar for December 12, 12:00PM JST. "
                         "A new desk lamp and matching shelf are arriving soon. "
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
              :sent-at "2026-12-17T12:00:00Z"
              :from {:name "Amazon.com" :email "no-reply@amazon.com"}
              :body (str "Delivery Estimate Update\n"
                         "We have received new release date information related to the order.\n"
                         "Ordered Shipped Out for delivery Delivered\n"
                         "Now Arriving Friday, January 15, 2027\n"
                         "1 item: Example Books\n"
                         "Order # 112-0000000-0000001")}))))

(defn- estimate-in
  "The delivery date read from one shipping mail by a user in a timezone."
  [timezone sent-at body]
  (:estimated-delivery
   (shipment/shipment-from-message
    (config/load-locales! (assoc-in (config/load-config! "config.edn") [:schedule :timezone] timezone))
    {:subject "Shipped" :sent-at sent-at :from {:name "Bookstore"} :body body})))

(deftest today-and-tomorrow-are-the-users-own-days-test
  (doseq [[timezone today tomorrow] [["America/Sao_Paulo" "2026-12-27" "2026-12-28"]
                                     ["UTC" "2026-12-28" "2026-12-29"]
                                     ["Pacific/Auckland" "2026-12-28" "2026-12-29"]]
          sent-at ["2026-12-28T01:30:00Z" "2026-12-27T22:30:00-03:00"]]
    (is (= [today tomorrow]
           [(estimate-in timezone sent-at "Seu pacote foi enviado! Chega hoje")
            (estimate-in timezone sent-at "Seu pacote foi enviado! Chega amanhã")])
        (str timezone " " sent-at)))
  (testing "tomorrow is the next calendar day, also when the clocks change in between"
    (is (= "2027-03-15" (estimate-in "America/New_York" "2027-03-15T03:30:00Z" "Seu pacote foi enviado! Chega amanhã")))
    (is (= "2027-03-14" (estimate-in "America/New_York" "2027-03-14T04:30:00Z" "Seu pacote foi enviado! Chega amanhã")))))

(deftest a-date-without-a-year-is-the-one-nearest-to-its-mail-test
  (doseq [[sent-at shown-date expected] [["2026-12-28T12:00:00Z" "January 5" "2027-01-05"]
                                         ["2027-01-02T12:00:00Z" "December 30" "2026-12-30"]
                                         ["2026-12-17T12:00:00Z" "December 22" "2026-12-22"]
                                         ["2026-12-17T12:00:00Z" "March 10" "2027-03-10"]
                                         ["2027-01-01T01:30:00Z" "December 31" "2026-12-31"]
                                         ["2027-12-28T12:00:00Z" "February 29" "2028-02-29"]
                                         ["2027-02-28T12:00:00Z" "February 29" nil]
                                         ["2027-08-31T12:00:00Z" "March 1" "2028-03-01"]
                                         ["2027-08-30T12:00:00Z" "March 1" "2027-03-01"]
                                         ["2025-12-28T12:00:00Z" "February 29" nil]
                                         ["2026-12-28T12:00:00Z" "February 31" nil]]]
    (is (= expected (estimate-in "America/Sao_Paulo" sent-at (str "Your package was shipped! Arriving " shown-date)))
        (str sent-at " " shown-date)))
  (testing "a date with its own year keeps it, and a mail without a moment dates nothing by itself"
    (is (= ["2025-01-05" "2025-01-05" nil nil]
           (mapv #(estimate-in "UTC" "2027-12-28T12:00:00Z" (str "Your package was shipped! " %))
                 ["Estimated delivery: January 5, 2025" "Arriving January 5, 2025"
                  "Estimated delivery: February 29, 2027" "Arriving February 29, 2027"])))
    (is (= [nil nil] (mapv #(estimate-in "UTC" nil %) ["Your package was shipped! Arriving January 5" "Seu pacote foi enviado! Chega hoje"])))))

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

(defn- status-of
  "The status read from one synthetic courier message."
  [text]
  (:status (shipment/shipment-from-message locales
                                           {:provider :gmail
                                            :message-id text
                                            :subject "Synthetic courier update"
                                            :from {:name "Example Courier"}
                                            :body text})))

(deftest out-for-delivery-is-recognised-in-every-supported-language-test
  (doseq [text ["Your package is out for delivery."
                "Your shipment is on FedEx vehicle for delivery."
                "Your shipment is with delivery courier."
                "Seu pacote saiu para entrega."
                "Seu objeto saiu para a entrega ao destinatário."
                "Prepare-se: seu pacote saiu para entrega."
                "Sua encomenda está em rota de entrega."
                "お荷物は配達中です。"
                "お荷物は持ち出し中です。"
                "Tu paquete está en reparto."
                "El pedido ha salido para entrega."
                "Votre colis est en cours de livraison."
                "Ihr Paket ist in Zustellung."
                "Il tuo pacco è in consegna."]]
    (is (= :out-for-delivery (status-of text)) text)))

(deftest an-announced-out-for-delivery-is-not-an-event-test
  (doseq [text ["We will email you when your package is out for delivery."
                "Your package will be out for delivery tomorrow."
                "Your package is not yet out for delivery."
                "Avisaremos quando seu pacote saiu para entrega."
                "Seu pacote ainda não saiu para entrega."
                "お荷物が配達中になりましたらお知らせします。"
                "Te avisaremos cuando tu paquete esté en reparto."
                "Nous vous écrirons lorsque votre colis sera en cours de livraison."
                "Wir melden uns, sobald Ihr Paket in Zustellung ist."
                "Ti avviseremo quando il tuo pacco è in consegna."]]
    (is (not= :out-for-delivery (status-of text)) text)))

(deftest an-announcement-does-not-hide-a-real-out-for-delivery-event-test
  (is (= :out-for-delivery
         (status-of (str "Tracking number: AB123456789CD. Your package is out for delivery. "
                         "Next time we will email you when your package is out for delivery.")))))

(deftest finished-or-returned-parcels-are-not-out-for-delivery-test
  (doseq [[text status] {"Seu objeto saiu para a entrega ao remetente." :return-to-sender
                         "お荷物の配達中でしたが、配達完了しました。" :delivered
                         "El paquete estaba en reparto y ha sido entregado." :delivered
                         "Votre colis en cours de livraison a été livré." :delivered
                         "Ihr Paket war in Zustellung und wurde zugestellt." :delivered
                         "Il tuo pacco è in consegna ed è stato consegnato." :delivered
                         "El paquete en reparto no pudo ser entregado." :delivery-attempt
                         "Votre colis en cours de livraison n'a pas pu être livré." :delivery-attempt
                         "Ihr Paket in Zustellung konnte nicht zugestellt werden." :delivery-attempt
                         "Il pacco è in consegna ma non è stato consegnato." :delivery-attempt
                         "お荷物は配達中でしたが、ご不在でした。" :recipient-unavailable}]
    (is (= status (status-of text)) text)))

(deftest progress-timelines-in-other-languages-are-not-events-test
  (doseq [text ["Pedido Enviado En reparto Entregado"
                "Commande Expédiée En cours de livraison Livrée colis"
                "Paket Versandt In Zustellung Zugestellt"
                "Pacco Spedito In consegna Consegnato"
                "ご注文 発送済み 配達中 配達完了"]]
    (is (not (#{:out-for-delivery :delivered} (status-of text))) text)))

(deftest upcoming-or-unrelated-out-for-delivery-wording-is-not-an-event-test
  (doseq [text ["Tracking number: AB123456789CD\nWe will email you again the day your package goes out for delivery."
                "Your package is expected out for delivery on December 27."
                "Your parcel is scheduled to be out for delivery tomorrow."
                "Get out for delivery alerts for your package by SMS."
                "Your package: Ordered > Shipped > Out for delivery > Delivery complete"
                "Version 2 is out for delivery to all users."
                "Your return parcel is out for delivery to the seller."
                "Seu pedido: Enviado > Em rota de entrega > Finalizado"
                "Próxima etapa do pedido: saiu para entrega."
                "Sua devolução saiu para entrega ao vendedor."
                "Próximo paso del paquete: en reparto."
                "Votre commande est expédiée et en cours de livraison vers le centre de tri."
                "Aktuell kommt es bei Ihrem Paket zu Verzögerungen in der Zustellung."
                "Numero di tracciamento: AB123456789IT\nSpedito\nIn consegna\n-\nConsegnato"
                "お荷物は配達中止となりました"
                "お荷物は明日配達中になる予定です"
                "お荷物の状況: 発送済み → 配達中 → 配達完了予定"]]
    (is (not (#{:out-for-delivery :delivered} (status-of text))) text)))

(deftest delivered-mail-with-its-history-is-not-out-for-delivery-test
  (doseq [text ["Sendungsnummer: 00340000000000000000\nIhr Paket ist zugestellt.\n08:10 In Zustellung\n12:30 Zugestellt"
                "Ihre Sendung wurde heute zugestellt. Zuvor war sie in Zustellung."
                "Votre colis est livré.\nColis en cours de livraison à 08:10"
                "Tu paquete ya está entregado. El paquete estuvo en reparto desde las 09:00."
                "Il tuo pacco è consegnato. Il pacco era in consegna."]]
    (is (= :delivered (status-of text)) text)))

(deftest surrounding-words-do-not-hide-an-out-for-delivery-event-test
  (doseq [text ["Votre colis commandé sur notre site est en cours de livraison."
                "Votre colis avec signature est en cours de livraison."
                "Votre colis est en cours de livraison.\nThis order was shipped by ACME."
                "Su pedido se ha clasificado y ha salido para entrega."
                "Disculpe el atraso: su paquete está en reparto."
                "SU PAQUETE SALIÓ A REPARTO"
                "Good news for when you get home today your package is out for delivery"
                "Your shipment is out with courier for delivery."
                "Se liga que seu pedido saiu para entrega"
                "Fique em casa quando puder pois seu pedido saiu para entrega"
                "お荷物は配達中です。ご不在の場合は再配達をご依頼ください。"
                "お荷物は配達中です。配達しましたらお知らせします。"
                "IL TUO PACCO È IN CONSEGNA"
                "Heute bis 18 Uhr ist Ihr Paket in Zustellung"]]
    (is (= :out-for-delivery (status-of text)) text)))

(deftest promised-notifications-are-not-out-for-delivery-events-test
  (doseq [text ["We'll notify you when your Amazon package is out for delivery."
                "Your items shipped. We'll email you when they're out for delivery."
                "We'll let you know when your order from Apple is out for delivery."
                "Your order has shipped! We'll send an update when your DHL parcel is out for delivery."
                "Avisaremos quando ele estiver em rota de entrega."
                "Avisaremos quando o produto do seu pedido estiver em rota de entrega."
                "Você receberá um aviso se o seu pedido saiu para entrega."
                "Wir benachrichtigen Sie zu Ihrem Paket, sobald es in Zustellung ist."
                "Wir informieren Sie, sobald Ihr DHL Paket in Zustellung ist."
                "Vous serez averti pour votre colis dès qu'il est en cours de livraison."
                "Te avisaremos cuando tu paquete de Amazon esté en reparto."
                "Ti avviseremo quando il tuo pacco Amazon è in consegna."
                "Votre commande est livrée par Colissimo sous 48h."
                "Il tuo ordine è consegnato da BRT in 24 ore."]]
    (is (not (#{:out-for-delivery :delivered} (status-of text))) text)))

(deftest courier-wording-around-the-event-still-counts-test
  (doseq [text ["Ihre Sendung ist in Zustellung. Zugestellt wird heute zwischen 12 und 14 Uhr."
                "Votre colis est en cours de livraison. Livré aujourd'hui avant 18h."
                "Tu pedido está en reparto. Entregado hoy antes de las 20:00."
                "Il tuo pacco è in consegna. Consegnato oggi entro le 18."
                "Numéro de suivi: AB123456789FR. Votre colis est en cours de livraison. Il est livré par Colissimo."
                "Ihre Sendung befindet sich in der Zustellung."
                "Il tuo pacco è ora in consegna."
                "Votre colis est en cours de distribution."
                "ただいま配達中です。"
                "Check if someone can sign because your package is out for delivery"
                "Contact us if you need help\nYour package is out for delivery"
                "Fale conosco quando quiser\nSeu pacote saiu para entrega"
                "O pedido que se encontrava no centro de distribuição agora está em rota de entrega"]]
    (is (= :out-for-delivery (status-of text)) text)))

(deftest denied-or-planned-loading-is-not-out-for-delivery-test
  (doseq [text ["Your package will be loaded onto the vehicle for delivery tomorrow."
                "Your package is to be placed on a FedEx vehicle for delivery."
                "Ihr Paket ist nicht in Zustellung."
                "Tu paquete no está en reparto."
                "Votre colis n'est pas en cours de livraison."
                "Il pacco non è in consegna."
                "荷物は配達中ではありません。"]]
    (is (nil? (status-of text)) text)))

(deftest a-denied-delivery-leaves-the-parcel-out-for-delivery-test
  (doseq [text ["Tu paquete sigue en reparto y no ha sido entregado."
                "Il pacco è in consegna e non è consegnato."
                "荷物は配達中です。まだ配達完了していません。"
                "Ihr Paket ist in Zustellung und noch nicht zugestellt."]]
    (is (= :out-for-delivery (status-of text)) text)))

(deftest a-completed-delivery-may-name-its-carrier-test
  (doseq [text ["Tu paquete ha sido entregado por DHL."
                "Votre colis a été livré par DHL."
                "Il pacco è stato consegnato dal corriere."]]
    (is (= :delivered (status-of text)) text)))

(deftest a-handover-to-the-carrier-is-not-a-delivery-test
  (doseq [text ["Tu paquete ha sido entregado al transportista."
                "Il tuo pacco è stato consegnato al corriere."]]
    (is (not= :delivered (status-of text)) text)))

(deftest a-store-handing-the-parcel-to-its-carrier-has-shipped-it-test
  (doseq [text ["Seu pedido foi entregue à transportadora."
                "Seu pacote foi entregue aos Correios."
                "Your order was delivered to the carrier."
                "Your package has been delivered to our shipping partner."
                "Your package has been delivered to our trusted shipping partner."
                "Your package was delivered to your courier."
                "Your package was delivered to DHL."
                "Your package was Delivered to DHL."
                "Your package successfully delivered to the carrier."
                "Your package got delivered to the carrier."
                "Your package was safely and securely delivered to DHL."
                "Your package was marked as delivered to the carrier."
                "Your order was successfully delivered to our shipping partner."
                "Seu pedido foi Entregue ao parceiro logístico."
                "Order 1001 delivered to the carrier."
                "Pedido entregue para transportadora."
                "Seu pedido foi finalmente entregue à transportadora."
                "Seu pedido acabou de ser entregue à transportadora."
                "Seu pedido foi entregue à nossa transportadora."
                "Seu pedido foi entregue ao parceiro logístico."
                "Seu pedido foi entregue para transportadora."
                "Seu pedido foi entregue à empresa de transporte."]]
    (is (= :shipped (status-of text)) text)))

(deftest a-promised-delivery-is-not-a-delivery-test
  (doseq [text ["Your package will be delivered tomorrow."
                "Your package will soon be delivered."
                "Your order is scheduled to be delivered on Friday."
                "Your package should be successfully delivered today."
                "Your package will not be delivered today."
                "Your package has not been delivered yet."
                "Once your package is delivered, tell us what you think."
                "We will email you when your package has been delivered."
                "Seu envio será entregue em breve."
                "Seu pedido será entregue amanhã."
                "Good news about your package, it'll be delivered tomorrow."
                "Your package has not yet been delivered."
                "Your package is not yet delivered."
                "Your package can be delivered to a locker."
                "Seu pedido pode ser entregue na portaria."
                "Queremos que seu pedido seja entregue logo."
                "Seu pedido vai ser entregue hoje."
                "Seu pedido deve ser entregue até sexta."
                "Seu pedido ainda não foi entregue."
                "Assim que o pedido for entregue, avalie sua compra."
                "Avisaremos quando seu pedido for entregue."]]
    (is (nil? (status-of text)) text)))

(deftest a-courier-slogan-is-not-a-delivery-test
  (is (nil? (status-of "Tracking number: AB123456789CD\nPayment complete.\nDHL Express - Excellence. Simply delivered."))))

(deftest a-failed-delivery-is-a-delivery-attempt-test
  (doseq [text ["Your package could not be delivered."
                "Your package couldn't be delivered today."
                "Your package was not delivered."
                "We were unable to have it done: your package cannot be delivered."
                "Your package was unable to be delivered."
                "Your package could not be successfully delivered."
                "Your package wasn't successfully delivered."
                "Your package was not successfully delivered."
                "Your package can not be delivered."
                "Seu pedido não pode ser entregue."
                "Seu pedido não pôde ser entregue."
                "Seu pedido não foi Entregue ao destinatário."
                "Seu pedido não foi entregue. O status do pedido será atualizado para Entregue após a entrega."
                "Seu pedido não foi entregue."]]
    (is (= :delivery-attempt (status-of text)) text)))

(deftest a-completed-delivery-survives-the-wording-around-it-test
  (doseq [text ["Your package was delivered."
                "Delivered: your package"
                "Your package has been delivered to the front desk."
                "Your order was delivered. Your next order will be delivered faster."
                "Tracking number: AB123456789CD\nDelivered\nDHL Express - Excellence. Simply delivered."
                "When you have a minute, rate us: your package was delivered."
                "Contact us if you need help Your package has been delivered"
                "Check the door when you get home because your package was delivered"
                "Seu pedido foi entregue."
                "Pedido Entregue"
                "Seu pedido foi entregue ao porteiro."
                "Seu pedido foi entregue. O próximo pedido será entregue em breve."]]
    (is (= :delivered (status-of text)) text)))

(deftest a-stated-delivery-counts-in-any-letter-case-and-layout-test
  (doseq [text ["Contact us if you need help your package has been delivered"
                "Contact us if you need help YOUR PACKAGE HAS BEEN DELIVERED"
                "Contact us if you need help Ihr Paket ist zugestellt Delivered"
                "Contact us if you need help Votre colis est livré Delivered"
                "Order 1001 Status Delivered December 12"
                "DELIVERED: your package"
                "Your order's been delivered."
                "We've delivered your package."
                "Your package is now delivered."
                "Package successfully delivered"
                "Your parcel was successfully delivered."
                "Your parcel was delivered to the company reception."
                "Your parcel was delivered to the partner locker."
                "Your parcel was delivered to your address by courier."
                "Objeto entregue ao destinatário"
                "PEDIDO ENTREGUE"
                "Pedido 1001 entregue"
                "Seu pedido já foi entregue."
                "Seu pedido acabou de ser entregue."
                "Seu pedido foi entregue à empresa de contabilidade."
                "Situação do pedido Entregue 12/12/2026"
                "Seu pedido 1001 Status Entregue"
                "Your package delivered"
                "Your parcel was just delivered."
                "Your package got delivered."
                "The status of your order has been updated to Delivered."
                "Your package was marked as \"Delivered\"."
                "O status do seu pedido foi atualizado para Entregue."
                "Seu pedido foi marcado como \"Entregue\"."
                "Your parcel was safely delivered."
                "Your parcel 1001 Status DELIVERED"
                "Your package has just been delivered to your front door."
                "Your order has now been delivered."
                "Order 1001 status: delivered on December 12."
                "Pedido 1001 status: entregue em 12/12/2026."
                "DHL has delivered your shipment."
                "Our courier delivered your order today."
                "Order 1001 December 12 Delivered"
                "Order 1001 December 12 DELIVERED"
                "Seu pedido 1001 12/12/2026 Entregue"
                "Contact us if your package needs attention now that it has been delivered."
                "Fale conosco se seu pedido tiver problemas agora que foi entregue."
                "Your package had been delivered."
                "Your package was safely and securely delivered."
                "Your package was marked as delivered."
                "Order 1001: delivered."
                "Seu pedido 1001: entregue."
                "Seu pedido foi finalmente entregue."]]
    (is (= :delivered (status-of text)) text)))

(deftest a-completed-delivery-wins-over-its-failed-attempts-test
  (doseq [text ["Your package could not be delivered yesterday. Your package was delivered today."
                "Your package was delivered. Your previous package was not delivered."
                "Seu pedido foi entregue. Seu pedido não pôde ser entregue ontem."
                "Seu pedido não foi entregue ontem. Seu pedido foi entregue hoje."]]
    (is (= :delivered (status-of text)) text)))

(deftest delivery-wording-that-states-no-delivery-is-not-an-event-test
  (doseq [text ["Your package could be delivered tomorrow."
                "Your package will have been delivered by Friday."
                "Your package should have been delivered by now."
                "Your package will be safely and securely delivered."
                "YOUR PACKAGE WILL BE DELIVERED TOMORROW"
                "Your package will be marked as delivered once it arrives."
                "Your package will show as Delivered once it arrives."
                "Your package is being delivered today."
                "Your package is not delivered."
                "Your package was never delivered."
                "Your package has not yet been successfully delivered."
                "Get your package delivered to a locker."
                "You can return the package within 30 days after it was delivered."
                "We will notify you when your package from The Book Shop is delivered."
                "If your order from The Book Shop was delivered, please leave a review."
                "If your package could not be delivered, we will try again."
                "Seu pedido não está entregue."
                "Seu pedido não havia sido entregue."
                "Seu pedido ainda não foi totalmente entregue."
                "Seu pedido será muito em breve entregue."
                "SEU PEDIDO SERÁ ENTREGUE AMANHÃ"
                "SEU PEDIDO SERÁ ENTREGUE HOJE"
                "If tracking shows Delivered but you haven't received your package, contact us."
                "If tracking shows \"Delivered\" but you haven't received your package, contact us."
                "Se aparecer Entregue e você não recebeu seu pedido, entre em contato."
                "Your package will show \"Delivered\" once it arrives."
                "Seu pedido será marcado como \"Entregue\" após a entrega."
                "Your package was not yet successfully delivered."
                "Your package was never successfully delivered."
                "Your package could be marked Delivered."
                "Your package status could be set to Delivered."
                "Your package has not got delivered."
                "Your package hasn't got delivered."
                "Your package never got delivered."
                "O status do seu pedido será atualizado para Entregue após a entrega."
                "O status do seu pedido aparecerá como Entregue após a entrega."
                "O status do seu pedido aparecerá como \"Entregue\" após a entrega."
                "O status do seu pedido vai mudar para \"Entregue\" após a entrega."
                "Your package had not been delivered."
                "Your parcel deserves Excellence, Simply Delivered"
                "Seu pedido deverá ter sido entregue até amanhã."
                "Seu pedido tem que ser entregue amanhã."
                "Se o pedido foi entregue, avalie sua compra."
                "Caso seu pedido tenha sido entregue, avalie sua compra."
                "Quando seu pedido estiver entregue, enviaremos uma confirmação."
                "Seu pedido será marcado como entregue após a entrega."
                "Seu pedido será marcado como Entregue após a entrega."]]
    (is (nil? (status-of text)) text)))

(deftest a-parcel-delivered-back-to-its-sender-is-a-return-test
  (doseq [text ["Your parcel was delivered back to the sender."
                "Your parcel was delivered to the original sender."
                "Your parcel was out for delivery yesterday and was delivered back to the sender today."
                "Seu pedido foi entregue para o remetente."
                "Seu pedido foi entregue ao nosso remetente."
                "Seu pedido foi entregue para nosso remetente."
                "Your package got delivered back to the sender."
                "Seu pedido foi entregue ao remetente."]]
    (is (= :return-to-sender (status-of text)) text)))

(deftest a-possible-return-does-not-hide-a-parcel-out-for-delivery-test
  (is (= :out-for-delivery
         (status-of "Your package is out for delivery. If delivery of the package fails, we will return to sender."))))

(deftest delivery-wording-survives-extra-spaces-and-wrapped-lines-test
  (doseq [[text status] {"Seu pedido não  foi entregue." :delivery-attempt
                         "Seu pedido não\tfoi entregue." :delivery-attempt
                         "Código de rastreio: AB123456789BR\nSeu pedido não foi\nEntregue." :delivery-attempt
                         "Tracking number: AB123456789CD\nYour package was not\nDelivered." :delivery-attempt
                         "Código de rastreio: AB123456789BR\nSeu pedido não\nfoi entregue." :delivery-attempt
                         "Your package has  been delivered." :delivered
                         "Tracking number: AB123456789CD\nYour package has been \r\n delivered." :delivered
                         "Tracking number: AB123456789CD\nYour package could not\nbe delivered." :delivery-attempt}]
    (is (= status (status-of text)) text)))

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

(deftest courier-code-labels-identify-the-parcel-test
  (doseq [[text code] {"Correios Tracking #: AB000000000BR" "AB000000000BR"
                       "TRACKING # : EF000000000US" "EF000000000US"
                       "Waybill no. GFUS00000000000000" "GFUS00000000000000"
                       "Waybill number: GFUS00000000000001" "GFUS00000000000001"
                       "Atualização do rastreio ME000AB00C0BR" "ME000AB00C0BR"}]
    (is (= code (:tracking-code (shipment/shipment-from-message locales {:subject "Update" :body text}))) text)))

(deftest words-after-a-courier-label-are-not-codes-test
  (is (nil? (shipment/shipment-from-message locales {:subject "Update" :body "Seu rastreio disponibiliza novas notificacoes"}))))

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
