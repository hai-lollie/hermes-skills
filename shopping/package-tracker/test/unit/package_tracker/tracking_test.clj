(ns package-tracker.tracking-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test :refer [match?]]
            [package-tracker.plugin.config :as config]
            [package-tracker.logic.tracking :as tracking]))

(def ^:private locales
  (config/load-locales! (assoc-in (config/load-config! "config.edn") [:schedule :timezone] "UTC")))

(def ^:private shipped-message
  {:provider :gmail
   :message-id "message-1"
   :subject "Bookstore: Shipping Confirmation"
   :sent-at "2026-12-12T09:00:00Z"
   :from {:name "Bookstore" :email "orders@example.test"}
   :body "Your order shipped. Tracking number: AB123456789CD. Order Number: B-1001. Estimated delivery: December 15, 2026"})

(deftest new-shipment-creates-an-outbox-reminder-test
  (let [state (tracking/record-messages locales {} [shipped-message] "2026-12-12T12:00:00Z")
        shipment-id "tracking:AB123456789CD"]
    (is (match? {:shipments {shipment-id {:shipment {:merchant "Bookstore"
                                                     :order-id "B-1001"
                                                     :carrier nil
                                                     :tracking-code "AB123456789CD"
                                                     :status :shipped
                                                     :estimated-delivery "2026-12-15"}}}
                 :pending {shipment-id {:shipment-id shipment-id
                                        :what "Bookstore order B-1001: Shipped. Tracking: AB123456789CD. Estimated delivery: 2026-12-15."
                                        :when "2026-12-15"}}}
                state))))

(deftest amazon-delivery-pulse-text-keeps-product-before-status-test
  (let [message {:provider :proton
                 :message-id "synthetic-amazon-delivered"
                 :subject "Delivery estimate update: Example Books"
                 :sent-at "2026-12-18T10:00:00Z"
                 :from {:name "Amazon.com" :email "no-reply@amazon.com"}
                 :body (str "Your package was delivered.\n"
                            "Ordered Shipped Out for delivery Delivered\n"
                            "1 item: Example Books\n"
                            "Order # 112-0000000-0000001")}
        state (tracking/record-messages locales {} [message] "2026-12-18T12:00:00Z")
        shipment-id "order:amazon.com:112-0000000-0000001"]
    (is (match? {:pending {shipment-id
                           {:what "Amazon.com order 112-0000000-0000001: Example Books. Delivered."}}}
                state))))

(deftest repeated-scan-does-not-duplicate-a-pending-reminder-test
  (let [first-state (tracking/record-messages locales {} [shipped-message] "2026-12-12T12:00:00Z")
        second-state (tracking/record-messages locales first-state [shipped-message] "2026-12-12T15:00:00Z")]
    (is (= 1 (count (:pending second-state))))
    (is (= (get-in first-state [:pending "tracking:AB123456789CD" :created-at])
           (get-in second-state [:pending "tracking:AB123456789CD" :created-at])))))

(deftest pulse-acknowledgement-suppresses-until-a-real-change-test
  (let [shipment-id "tracking:AB123456789CD"
        scanned (tracking/record-messages locales {} [shipped-message] "2026-12-12T12:00:00Z")
        acknowledged (tracking/acknowledge-pulse scanned shipment-id
                                                 {:id "pulse-1" :comes-at "2026-12-15"}
                                                 "2026-12-12T12:01:00Z" "UTC")
        unchanged (tracking/record-messages locales acknowledged [shipped-message] "2026-12-12T15:00:00Z")
        delivered-message (assoc shipped-message
                                 :message-id "message-2"
                                 :sent-at "2026-12-15T10:00:00Z"
                                 :subject "Bookstore: Delivered"
                                 :body "Your package was delivered. Tracking number: AB123456789CD. Order Number: B-1001")
        changed (tracking/record-messages locales unchanged [delivered-message] "2026-12-15T12:00:00Z")]
    (is (empty? (:pending unchanged)))
    (is (= "pulse-1" (get-in unchanged [:shipments shipment-id :last-pulse :id])))
    (is (match? {:pending {shipment-id {:what "Bookstore order B-1001: Delivered. Tracking: AB123456789CD."}}}
                changed))))

(deftest same-tracking-code-across-providers-is-one-shipment-test
  (let [proton-copy (assoc shipped-message :provider :proton :message-id "message-copy")
        state (tracking/record-messages locales {} [shipped-message proton-copy] "2026-12-12T12:00:00Z")]
    (is (= 1 (count (:shipments state))))
    (is (= 1 (count (:pending state))))))

(deftest distinct-orders-from-one-merchant-stay-separate-test
  (let [second-order {:provider :gmail
                      :message-id "synthetic-second-order"
                      :subject "Order #B-1002 confirmed"
                      :sent-at "2026-12-12T08:30:00Z"
                      :from {:name "Bookstore" :email "orders@example.test"}
                      :body "Thank you for your order!"}
        first-order (assoc second-order
                           :message-id "synthetic-first-order"
                           :subject "Order #B-1001 confirmed")
        state (tracking/record-messages locales {} [first-order second-order] "2026-12-12T10:00:00Z")]
    (is (= #{"order:bookstore:B-1001" "order:bookstore:B-1002"}
           (set (keys (:shipments state)))))
    (is (= 2 (count (:pending state))))))

(deftest message-only-parcels-do-not-merge-by-merchant-test
  (let [first-update (assoc shipped-message
                            :message-id "synthetic-message-only-1"
                            :subject "Bookstore: Shipping Confirmation"
                            :body "Your order shipped.")
        second-update (assoc first-update :message-id "synthetic-message-only-2")
        state (tracking/record-messages locales {} [first-update second-update] "2026-12-12T12:00:00Z")]
    (is (= #{"message::gmail:synthetic-message-only-1" "message::gmail:synthetic-message-only-2"}
           (set (keys (:shipments state)))))
    (is (= 2 (count (:pending state))))))

(deftest order-first-and-later-tracking-code-are-one-shipment-test
  (let [order-message {:provider :gmail
                       :message-id "synthetic-order-first"
                       :subject "Order #B-1001 confirmed"
                       :sent-at "2026-12-12T08:00:00Z"
                       :from {:name "Bookstore" :email "orders@example.test"}
                       :body "Thank you for your order!"}
        first-state (tracking/record-messages locales {} [order-message] "2026-12-12T10:00:00Z")
        second-state (tracking/record-messages locales first-state [shipped-message] "2026-12-12T15:00:00Z")
        shipment-id "tracking:AB123456789CD"]
    (is (= 1 (count (:shipments second-state))))
    (is (= 1 (count (:pending second-state))))
    (is (match? {:shipments {shipment-id {:shipment {:order-id "B-1001"
                                                     :tracking-code "AB123456789CD"
                                                     :status :shipped}}}
                 :pending {shipment-id {:created-at "2026-12-12T10:00:00Z"}}}
                second-state))))

(deftest consolidated-order-id-still-acknowledges-and-confirms-the-tracking-parcel-test
  (let [order-message {:provider :gmail
                       :message-id "synthetic-alias-order"
                       :subject "Order #B-1001 confirmed"
                       :sent-at "2026-12-12T08:00:00Z"
                       :from {:name "Bookstore" :email "orders@example.test"}
                       :body "Thank you for your order!"}
        order-id "order:bookstore:B-1001"
        shipment-id "tracking:AB123456789CD"
        order-state (tracking/record-messages locales {} [order-message] "2026-12-12T10:00:00Z")
        consolidated (tracking/record-messages locales order-state [shipped-message] "2026-12-12T15:00:00Z")
        acknowledged (tracking/acknowledge-pulse consolidated order-id
                                                 {:id "pulse-alias-1" :comes-at "2026-12-15"}
                                                 "2026-12-12T15:01:00Z" "UTC")
        confirmed (tracking/confirm-delivery acknowledged order-id "2026-12-15T09:00:00Z")]
    (is (empty? (:pending acknowledged)))
    (is (= "pulse-alias-1" (get-in acknowledged [:shipments shipment-id :last-pulse :id])))
    (is (match? {:status :delivered :status-source :user-confirmed}
                (get-in confirmed [:shipments shipment-id :shipment])))
    (is (= 1 (count (:shipments confirmed))))))

(deftest distinct-tracking-codes-for-one-order-stay-separate-test
  (let [order-message {:provider :gmail
                       :message-id "synthetic-multi-parcel-order"
                       :subject "Order #B-1001 confirmed"
                       :sent-at "2026-12-12T08:00:00Z"
                       :from {:name "Bookstore" :email "orders@example.test"}
                       :body "Thank you for your order!"}
        second-parcel (assoc shipped-message
                             :message-id "synthetic-second-parcel"
                             :sent-at "2026-12-12T10:00:00Z"
                             :body (str/replace (:body shipped-message) "AB123456789CD" "XY987654321DC"))
        order-state (tracking/record-messages locales {} [order-message] "2026-12-12T10:00:00Z")
        first-parcel-state (tracking/record-messages locales order-state [shipped-message] "2026-12-12T11:00:00Z")
        both-parcels (tracking/record-messages locales first-parcel-state [second-parcel] "2026-12-12T12:00:00Z")
        replayed (tracking/record-messages locales both-parcels [order-message] "2026-12-12T13:00:00Z")]
    (is (= #{"tracking:AB123456789CD" "tracking:XY987654321DC"}
           (set (keys (:shipments both-parcels)))))
    (is (= 2 (count (:pending both-parcels))))
    (is (= (set (keys (:shipments both-parcels)))
           (set (keys (:shipments replayed)))))
    (is (= (:pending both-parcels) (:pending replayed)))))

(deftest legacy-duplicates-collapse-without-reopening-an-acknowledged-reminder-test
  (let [order-message {:provider :gmail
                       :message-id "synthetic-legacy-order"
                       :subject "Order #B-1001 confirmed"
                       :sent-at "2026-12-12T08:00:00Z"
                       :from {:name "Bookstore" :email "orders@example.test"}
                       :body "Thank you for your order!"}
        order-state (tracking/record-messages locales {} [order-message] "2026-12-12T10:00:00Z")
        shipment-id "tracking:AB123456789CD"
        tracking-state (tracking/record-messages locales {} [shipped-message] "2026-12-12T12:00:00Z")
        acknowledged (tracking/acknowledge-pulse tracking-state shipment-id
                                                 {:id "pulse-legacy-1" :comes-at "2026-12-15"}
                                                 "2026-12-12T12:01:00Z" "UTC")
        legacy-state {:version 1
                      :shipments (merge (:shipments order-state) (:shipments acknowledged))
                      :pending (:pending order-state)}
        consolidated (tracking/record-messages locales legacy-state [shipped-message] "2026-12-12T15:00:00Z")]
    (is (= 2 (count (:shipments legacy-state))))
    (is (= 1 (count (:shipments consolidated))))
    (is (empty? (:pending consolidated)))
    (is (= "pulse-legacy-1" (get-in consolidated [:shipments shipment-id :last-pulse :id])))))

(deftest consolidation-retains-the-current-pending-reminder-not-an-older-duplicate-test
  (let [order-message {:provider :gmail
                       :message-id "synthetic-pending-order"
                       :subject "Order #B-1001 confirmed"
                       :sent-at "2026-12-12T08:00:00Z"
                       :from {:name "Bookstore" :email "orders@example.test"}
                       :body "Thank you for your order!"}
        delivered-message (assoc shipped-message
                                 :message-id "synthetic-pending-delivered"
                                 :subject "Bookstore: Delivered"
                                 :sent-at "2026-12-13T09:00:00Z"
                                 :body "Your package was delivered. Tracking number: AB123456789CD. Order Number: B-1001")
        order-state (tracking/record-messages locales {} [order-message] "2026-12-12T10:00:00Z")
        shipment-id "tracking:AB123456789CD"
        delivered-state (tracking/record-messages locales {} [delivered-message] "2026-12-13T12:00:00Z")
        legacy-state {:version 1
                      :shipments (merge (:shipments order-state) (:shipments delivered-state))
                      :pending (merge (:pending order-state) (:pending delivered-state))}
        historical (tracking/record-messages locales legacy-state [delivered-message] "2026-12-16T12:00:00Z")
        replayed (tracking/record-messages locales historical [delivered-message] "2026-12-17T12:00:00Z")]
    (is (match? {:created-at "2026-12-13T12:00:00Z"
                 :fingerprint {:status :delivered}}
                (get-in historical [:pending shipment-id])))
    (is (match? {:created-at "2026-12-13T12:00:00Z"
                 :fingerprint {:status :delivered}}
                (get-in replayed [:pending shipment-id])))
    (is (= 1 (count (:shipments replayed))))
    (is (= 1 (count (:pending replayed))))))

(deftest legacy-duplicates-preserve-a-tracking-side-confirmed-delivery-test
  (let [order-message {:provider :gmail
                       :message-id "synthetic-confirmed-order"
                       :subject "Order #B-1001 confirmed"
                       :sent-at "2026-12-13T08:00:00Z"
                       :from {:name "Bookstore" :email "orders@example.test"}
                       :body "Thank you for your order!"}
        order-state (tracking/record-messages locales {} [order-message] "2026-12-13T10:00:00Z")
        shipment-id "tracking:AB123456789CD"
        tracking-state (tracking/record-messages locales {} [shipped-message] "2026-12-12T12:00:00Z")
        confirmed (tracking/confirm-delivery tracking-state shipment-id "2026-12-17T12:00:00Z")
        legacy-state {:version 1
                      :shipments (merge (:shipments order-state) (:shipments confirmed))
                      :pending (:pending order-state)}
        consolidated (tracking/record-messages locales legacy-state [shipped-message] "2026-12-17T15:00:00Z")]
    (is (= 1 (count (:shipments consolidated))))
    (is (match? {:status :delivered
                 :estimated-delivery nil
                 :status-source :user-confirmed
                 :status-confirmed-at "2026-12-17T12:00:00Z"}
                (get-in consolidated [:shipments shipment-id :shipment])))
    (is (empty? (:pending consolidated)))))

(deftest historical-delivered-mail-is-baselined-without-pulse-spam-test
  (let [old-delivered (assoc shipped-message
                             :subject "Bookstore: Delivered"
                             :body "Your package was delivered. Tracking number: AB123456789CD."
                             :sent-at "2026-11-20T10:00:00Z")
        state (tracking/record-messages locales {} [old-delivered] "2026-12-12T12:00:00Z")]
    (is (= 1 (count (:shipments state))))
    (is (empty? (:pending state)))))

(deftest historical-order-confirmation-is-baselined-without-pulse-spam-test
  (let [old-confirmation (assoc shipped-message
                                :subject "Order #B-1001 confirmed"
                                :body "Thank you for your order!"
                                :sent-at "2026-11-20T10:00:00Z")
        state (tracking/record-messages locales {} [old-confirmation] "2026-12-12T12:00:00Z")]
    (is (= 1 (count (:shipments state))))
    (is (empty? (:pending state)))))

(deftest historical-rescan-keeps-an-unacknowledged-confirmation-pending-test
  (let [order-message {:provider :gmail
                       :message-id "synthetic-historical-pending"
                       :subject "Order #B-1001 confirmed"
                       :sent-at "2026-12-12T08:00:00Z"
                       :from {:name "Bookstore" :email "orders@example.test"}
                       :body "Thank you for your order!"}
        shipment-id "order:bookstore:B-1001"
        recent (tracking/record-messages locales {} [order-message] "2026-12-12T10:00:00Z")
        historical (tracking/record-messages locales recent [order-message] "2026-12-15T10:00:00Z")
        replayed (tracking/record-messages locales historical [order-message] "2026-12-16T10:00:00Z")]
    (is (match? {:created-at "2026-12-12T10:00:00Z"}
                (get-in historical [:pending shipment-id])))
    (is (match? {:created-at "2026-12-12T10:00:00Z"}
                (get-in replayed [:pending shipment-id])))
    (is (= 1 (count (:shipments replayed))))))

(deftest marketplace-progress-creates-shipped-pulse-text-test
  (let [message {:provider :proton
                 :message-id "synthetic-marketplace-progress"
                 :subject "Enviado: Produto Exemplo"
                 :sent-at "2026-12-15T09:00:00Z"
                 :from {:name "Amazon.com.br" :email "shipment-tracking@amazon.com.br"}
                 :body (str "Seu pacote foi enviado! "
                            "Pedido feito Enviado Saiu para entrega Entregue Chega em 23 dezembro "
                            "Pedido nº 701-0000000-0000001")}
        shipment-id "order:amazon.com.br:701-0000000-0000001"
        state (tracking/record-messages locales {} [message] "2026-12-15T12:00:00Z")]
    (is (match? {:pending {shipment-id {:what "Amazon.com.br order 701-0000000-0000001: Produto Exemplo. Shipped."}}}
                state))))

(deftest damaged-marketplace-parcel-creates-precise-pulse-text-without-stale-eta-test
  (let [message {:provider :proton
                 :message-id "synthetic-damaged-marketplace-parcel"
                 :subject "Possível problema de entrega: Produto Exemplo"
                 :sent-at "2026-12-16T21:00:00Z"
                 :from {:name "Amazon.com.br" :email "order-update@amazon.com.br"}
                 :body (str "O pacote foi danificado e será devolvido. "
                            "Pedido nº 701-0000000-0000001 "
                            "Código de rastreamento: SKAMZUS0000000000 "
                            "Previsão de entrega: 18/12/2026")}
        shipment-id "tracking:SKAMZUS0000000000"
        state (tracking/record-messages locales {} [message] "2026-12-16T22:00:00Z")
        reminder (get-in state [:pending shipment-id])]
    (is (match? {:what "Amazon.com.br order 701-0000000-0000001: Produto Exemplo. Damaged, returning to sender. Tracking: SKAMZUS0000000000."}
                reminder))
    (is (not (contains? reminder :when)))))

(deftest long-product-name-does-not-hide-pulse-exception-and-tracking-test
  (let [product-name (str "Aspirador de colchão com luz UV-C, "
                          (apply str (repeat 18 "sucção forte, "))
                          "filtro HEPA")
        message {:provider :proton
                 :message-id "synthetic-long-product-name"
                 :subject (str "Possível problema de entrega: " product-name)
                 :sent-at "2026-12-16T21:00:00Z"
                 :from {:name "Amazon.com.br" :email "order-update@amazon.com.br"}
                 :body (str "O pacote foi danificado e será devolvido. "
                            "Pedido nº 701-0000000-0000001 "
                            "Código de rastreamento: SKAMZUS0000000000")}
        state (tracking/record-messages locales {} [message] "2026-12-16T22:00:00Z")
        what (get-in state [:pending "tracking:SKAMZUS0000000000" :what])]
    (is (match? {:within-pulse-limit? true
                 :names-product? true
                 :shortens-product? true
                 :keeps-order? true
                 :keeps-exception? true
                 :keeps-tracking? true}
                {:within-pulse-limit? (<= (count what) 300)
                 :names-product? (str/includes? what "Aspirador de colchão")
                 :shortens-product? (str/includes? what "…")
                 :keeps-order? (str/includes? what "701-0000000-0000001")
                 :keeps-exception? (str/includes? what "Damaged, returning to sender")
                 :keeps-tracking? (str/includes? what "SKAMZUS0000000000")}))))

(deftest portuguese-order-confirmation-creates-expected-pulse-text-test
  (let [message {:provider :proton
                 :message-id "synthetic-store-confirmation"
                 :subject "O seu pedido foi confirmado (n.º 10001)"
                 :sent-at "2026-12-14T09:00:00Z"
                 :from {:name "Loja Exemplo" :email "orders@example.test"}
                 :body (str "Pedido\nn.º\n10001\n"
                            "Resumo do pedido\n"
                            "Produto Exemplo\n"
                            "Esse email foi enviado como uma notificação desse site.")}
        shipment-id "order:loja exemplo:10001"
        state (tracking/record-messages locales {} [message] "2026-12-14T12:00:00Z")]
    (is (match? {:pending {shipment-id {:what "Loja Exemplo order 10001: Produto Exemplo. Order confirmed."}}}
                state))))

(deftest user-confirmed-delivery-survives-repeated-shipped-mail-test
  (let [shipment-id "tracking:AB123456789CD"
        shipped (tracking/record-messages locales {} [shipped-message] "2026-12-12T12:00:00Z")
        confirmed (tracking/confirm-delivery shipped shipment-id "2026-12-17T12:00:00Z")
        rescanned (tracking/record-messages locales confirmed [shipped-message] "2026-12-17T13:00:00Z")]
    (is (match? {:shipments {shipment-id {:shipment {:status :delivered
                                                     :estimated-delivery nil
                                                     :status-source :user-confirmed
                                                     :status-confirmed-at "2026-12-17T12:00:00Z"}}}
                 :pending {}}
                confirmed))
    (is (= :delivered (get-in rescanned [:shipments shipment-id :shipment :status])))
    (is (nil? (get-in rescanned [:shipments shipment-id :shipment :estimated-delivery])))
    (is (empty? (:pending rescanned)))))

(deftest carrier-enrichment-does-not-requeue-a-user-confirmed-delivery-test
  (let [base-locales (mapv (fn [locale]
                             (if (= "en-US" (:locale locale))
                               (update locale :carrier-patterns
                                       (fn [patterns]
                                         (mapv #(str/replace % "|YunExpress" "") patterns)))
                               locale))
                           locales)
        shipping-update {:provider :proton
                         :message-id "synthetic-yunexpress-upgrade"
                         :subject "Your shipping status has been updated"
                         :sent-at "2026-12-23T00:00:00Z"
                         :from {:name "Example Studio" :email "store@example.invalid"}
                         :body "ORDER #1001\nYunExpress tracking number: YT1000000000000000"}
        shipment-id "tracking:YT1000000000000000"
        before-upgrade (tracking/record-messages
                        base-locales {} [shipping-update] "2026-12-23T01:00:00Z")
        confirmed (tracking/confirm-delivery before-upgrade shipment-id "2026-12-23T02:00:00Z")
        after-upgrade (tracking/record-messages
                       locales confirmed [shipping-update] "2026-12-24T01:00:00Z")]
    (is (nil? (get-in before-upgrade [:shipments shipment-id :shipment :carrier])))
    (is (empty? (:pending confirmed)))
    (is (match? {:status :delivered
                 :status-source :user-confirmed
                 :carrier "YunExpress"}
                (get-in after-upgrade [:shipments shipment-id :shipment])))
    (is (empty? (:pending after-upgrade)))))

(deftest confirm-delivery-refuses-an-unknown-shipment-test
  (is (thrown-with-msg? clojure.lang.ExceptionInfo #"No shipment matches the supplied ID"
                        (tracking/confirm-delivery {:shipments {}} "tracking:XX000000000XX" "2026-12-17T12:00:00Z"))))

(deftest newer-mail-never-reopens-a-confirmed-delivery-test
  (let [shipment-id "tracking:AB123456789CD"
        confirmed (-> (tracking/record-messages locales {} [shipped-message] "2026-12-12T12:00:00Z")
                      (tracking/confirm-delivery shipment-id "2026-12-17T12:00:00Z"))
        newer-shipped (assoc shipped-message :sent-at "2026-12-30T12:00:00Z")
        rescanned (tracking/record-messages locales confirmed [newer-shipped] "2026-12-30T13:00:00Z")]
    (is (match? {:status :delivered :estimated-delivery nil :status-source :user-confirmed}
                (get-in rescanned [:shipments shipment-id :shipment])))
    (is (empty? (:pending rescanned)))))

(def ^:private out-for-delivery-message
  (assoc shipped-message
         :message-id "message-out-for-delivery"
         :sent-at "2026-12-15T11:00:00Z"
         :subject "Bookstore: Out for delivery"
         :body "Your package is out for delivery. Tracking number: AB123456789CD. Order Number: B-1001"))

(defn- scanned
  "State after scanning messages at one instant."
  [state scanned-at & messages]
  (tracking/record-messages locales state messages scanned-at))

(deftest out-for-delivery-mail-raises-an-alert-test
  (let [state (scanned {} "2026-12-15T13:00:00Z" shipped-message out-for-delivery-message)]
    (is (match? [{:shipment-id "tracking:AB123456789CD"
                  :what "Bookstore order B-1001: Out for delivery. Tracking: AB123456789CD. Estimated delivery: 2026-12-15."}]
                (tracking/out-for-delivery-alerts state "2026-12-15T13:00:00Z")))))

(deftest other-updates-raise-no-alert-test
  (is (empty? (tracking/out-for-delivery-alerts (scanned {} "2026-12-12T12:00:00Z" shipped-message)
                                                "2026-12-12T12:00:00Z"))))

(deftest day-old-out-for-delivery-mail-raises-no-alert-test
  (let [state (scanned {} "2026-12-16T10:59:00Z" out-for-delivery-message)]
    (is (= 1 (count (tracking/out-for-delivery-alerts state "2026-12-16T11:00:00Z"))))
    (is (empty? (tracking/out-for-delivery-alerts state "2026-12-16T11:00:01Z")))
    (is (= 1 (count (:pending state))))))

(deftest a-package-is-alerted-out-for-delivery-only-once-test
  (let [shipment-id "tracking:AB123456789CD"
        alerted (tracking/acknowledge-pulse (scanned {} "2026-12-15T13:00:00Z" out-for-delivery-message)
                                            shipment-id {:id "pulse-1"} "2026-12-15T13:01:00Z" "UTC")
        attempted (scanned alerted "2026-12-15T21:00:00Z"
                           (assoc out-for-delivery-message
                                  :message-id "message-attempt"
                                  :sent-at "2026-12-15T20:00:00Z"
                                  :subject "Bookstore: update"
                                  :body "Delivery attempt for your package. Tracking number: AB123456789CD"))
        second-round (scanned attempted "2026-12-16T13:00:00Z"
                              (assoc out-for-delivery-message
                                     :message-id "message-second-round"
                                     :sent-at "2026-12-16T11:00:00Z"))
        delivered (scanned second-round "2026-12-16T18:00:00Z"
                           (assoc out-for-delivery-message
                                  :message-id "message-delivered"
                                  :sent-at "2026-12-16T17:00:00Z"
                                  :subject "Bookstore: update"
                                  :body "Your package was delivered. Tracking number: AB123456789CD"))]
    (is (= :delivery-attempt (get-in attempted [:pending shipment-id :fingerprint :status])))
    (is (= :out-for-delivery (get-in second-round [:shipments shipment-id :shipment :status])))
    (is (empty? (:pending second-round)))
    (is (= :delivered (get-in delivered [:pending shipment-id :fingerprint :status])))))

(deftest repeated-courier-updates-for-one-tracking-code-alert-once-test
  (let [update-message (assoc out-for-delivery-message
                              :message-id "message-update-1"
                              :subject "Atualização do rastreio AB000000000BR"
                              :body "Houve uma atualização em seu rastreio AB000000000BR. Objeto saiu para entrega")
        alerted (tracking/acknowledge-pulse (scanned {} "2026-12-15T13:00:00Z" update-message)
                                            "tracking:AB000000000BR" {:id "pulse-1"} "2026-12-15T13:01:00Z" "UTC")
        repeated (scanned alerted "2026-12-18T13:00:00Z"
                          (assoc update-message :message-id "message-update-2" :sent-at "2026-12-18T11:00:00Z"))]
    (is (= 1 (count (:shipments repeated))))
    (is (empty? (:pending repeated)))))

(deftest an-alerted-order-stays-alerted-when-its-tracking-code-arrives-test
  (let [order-only (assoc out-for-delivery-message
                          :body "Your package is out for delivery. Order Number: B-1001")
        alerted (tracking/acknowledge-pulse (scanned {} "2026-12-15T13:00:00Z" order-only)
                                            "order:bookstore:B-1001" {:id "pulse-1"} "2026-12-15T13:01:00Z" "UTC")
        consolidated (scanned alerted "2026-12-15T15:00:00Z"
                              (assoc out-for-delivery-message :message-id "message-with-code"))]
    (is (= ["tracking:AB123456789CD"] (keys (:shipments consolidated))))
    (is (empty? (:pending consolidated)))))

(deftest two-parcels-of-one-order-are-alerted-separately-test
  (let [second-parcel (assoc out-for-delivery-message
                             :message-id "message-second-parcel"
                             :body "Your package is out for delivery. Tracking number: EF123456789GH. Order Number: B-1001")
        alerted (tracking/acknowledge-pulse (scanned {} "2026-12-15T13:00:00Z" out-for-delivery-message)
                                            "tracking:AB123456789CD" {:id "pulse-1"} "2026-12-15T13:01:00Z" "UTC")]
    (is (match? [{:shipment-id "tracking:EF123456789GH"}]
                (tracking/out-for-delivery-alerts (scanned alerted "2026-12-15T15:00:00Z" second-parcel)
                                                  "2026-12-15T15:00:00Z")))))

(deftest a-carrier-page-raises-the-same-single-alert-test
  (let [shipment-id "tracking:AB123456789CD"
        shipped (tracking/acknowledge-pulse (scanned {} "2026-12-12T12:00:00Z" shipped-message)
                                            shipment-id {:id "pulse-1"} "2026-12-12T12:01:00Z" "UTC")
        confirmed (tracking/confirm-out-for-delivery shipped shipment-id "2026-12-15T13:00:00Z")
        alerted (tracking/acknowledge-pulse confirmed shipment-id {:id "pulse-2"} "2026-12-15T13:01:00Z" "UTC")]
    (is (match? {:status :out-for-delivery
                 :status-source :official-carrier
                 :status-confirmed-at "2026-12-15T13:00:00Z"}
                (get-in confirmed [:shipments shipment-id :shipment])))
    (is (match? [{:shipment-id shipment-id}]
                (tracking/out-for-delivery-alerts confirmed "2026-12-15T13:00:00Z")))
    (is (empty? (:pending (scanned alerted "2026-12-15T15:00:00Z" shipped-message out-for-delivery-message))))
    (is (empty? (:pending (tracking/confirm-out-for-delivery alerted shipment-id "2026-12-15T15:00:00Z"))))))

(deftest a-confirmed-status-survives-older-mail-and-yields-to-newer-mail-test
  (let [shipment-id "tracking:AB123456789CD"
        confirmed (tracking/confirm-out-for-delivery (scanned {} "2026-12-12T12:00:00Z" shipped-message)
                                                     shipment-id "2026-12-15T13:00:00Z")
        delivered-message (assoc out-for-delivery-message
                                 :message-id "message-delivered"
                                 :sent-at "2026-12-15T12:50:00Z"
                                 :subject "Bookstore: update"
                                 :body "Your package was delivered. Tracking number: AB123456789CD")]
    (is (match? {:status :out-for-delivery}
                (get-in (scanned confirmed "2026-12-15T15:00:00Z" shipped-message)
                        [:shipments shipment-id :shipment])))
    (is (match? {:status :delivered}
                (get-in (scanned confirmed "2026-12-15T15:00:00Z" delivered-message)
                        [:shipments shipment-id :shipment])))))

(deftest a-carrier-page-never-reopens-a-finished-parcel-test
  (let [shipment-id "tracking:AB123456789CD"
        delivered (tracking/confirm-delivery (scanned {} "2026-12-12T12:00:00Z" shipped-message)
                                             shipment-id "2026-12-15T13:00:00Z")]
    (is (= delivered (tracking/confirm-out-for-delivery delivered shipment-id "2026-12-15T15:00:00Z")))))

(deftest a-fresh-message-without-status-does-not-revive-an-old-event-test
  (let [customs-message (assoc out-for-delivery-message
                               :message-id "message-customs"
                               :sent-at "2026-12-19T11:00:00Z"
                               :subject "Import fees"
                               :body "Please pay the import fees. Tracking number: AB123456789CD")
        state (scanned {} "2026-12-19T13:00:00Z" out-for-delivery-message customs-message)]
    (is (= :out-for-delivery (get-in state [:shipments "tracking:AB123456789CD" :shipment :status])))
    (is (empty? (tracking/out-for-delivery-alerts state "2026-12-19T13:00:00Z")))))

(deftest a-package-notified-before-alerts-existed-is-not-alerted-again-test
  (let [shipment-id "tracking:AB123456789CD"
        legacy (-> (tracking/acknowledge-pulse (scanned {} "2026-12-15T13:00:00Z" out-for-delivery-message)
                                               shipment-id {:id "pulse-1"} "2026-12-15T13:01:00Z" "UTC")
                   (update-in [:shipments shipment-id] dissoc :out-for-delivery-alerted-at)
                   (assoc-in [:shipments shipment-id :last-notified-fingerprint :order-id] nil))]
    (is (empty? (:pending (scanned legacy "2026-12-15T15:00:00Z" out-for-delivery-message))))))

(deftest carrier-provenance-and-order-follow-the-newest-evidence-test
  (let [shipment-id "tracking:AB123456789CD"
        confirmed (tracking/confirm-out-for-delivery (scanned {} "2026-12-12T12:00:00Z" shipped-message)
                                                     shipment-id "2026-12-15T13:00:00Z")
        update-message (fn [sent-at body]
                         (assoc out-for-delivery-message
                                :message-id (str "message-" sent-at) :sent-at sent-at :subject "Bookstore: update"
                                :body (str body " Tracking number: AB123456789CD")))
        parcel-after (fn [message]
                       (get-in (scanned confirmed "2026-12-16T12:00:00Z" message) [:shipments shipment-id :shipment]))]
    (is (match? {:status :out-for-delivery :status-source :official-carrier}
                (parcel-after (update-message "2026-12-14T18:00:00Z" "Your package is in transit."))))
    (let [delayed (parcel-after (update-message "2026-12-15T14:00:00Z" "Your package is delayed."))]
      (is (= :delayed (:status delayed)))
      (is (nil? (:status-source delayed)))
      (is (nil? (:status-confirmed-at delayed))))))

(deftest a-legacy-notification-still-counts-after-a-later-status-test
  (let [shipment-id "tracking:AB123456789CD"
        update-message (fn [message-id sent-at body]
                         (assoc out-for-delivery-message
                                :message-id message-id :sent-at sent-at :subject "Bookstore: update"
                                :body (str body " Tracking number: AB123456789CD")))
        attempt (update-message "message-attempt" "2026-12-15T20:00:00Z" "Delivery attempt for your package.")
        second-round (update-message "message-second-round" "2026-12-16T11:00:00Z" "Your package is out for delivery.")
        legacy (-> (tracking/acknowledge-pulse (scanned {} "2026-12-15T13:00:00Z" out-for-delivery-message)
                                               shipment-id {:id "pulse-1"} "2026-12-15T13:01:00Z" "UTC")
                   (update-in [:shipments shipment-id] dissoc :out-for-delivery-alerted-at))
        acknowledge-attempt (fn [state]
                              (tracking/acknowledge-pulse state shipment-id {:id "pulse-2"} "2026-12-15T21:01:00Z" "UTC"))
        attempted (scanned legacy "2026-12-15T21:00:00Z" attempt)
        pending-before-upgrade (update-in attempted [:shipments shipment-id] dissoc :out-for-delivery-alerted-at)]
    (doseq [state [attempted pending-before-upgrade]]
      (is (empty? (:pending (scanned (acknowledge-attempt state) "2026-12-16T13:00:00Z" second-round)))))))

(deftest unseen-delivered-mail-wins-after-repeated-confirmations-test
  (let [shipment-id "tracking:AB123456789CD"
        confirmed (-> (scanned {} "2026-12-12T12:00:00Z" shipped-message)
                      (tracking/confirm-out-for-delivery shipment-id "2026-12-15T10:00:00Z")
                      (tracking/confirm-out-for-delivery shipment-id "2026-12-15T11:00:00Z"))
        delivered-message (assoc out-for-delivery-message
                                 :message-id "message-delivered" :sent-at "2026-12-15T09:00:00Z"
                                 :subject "Bookstore: update"
                                 :body "Your package was delivered. Tracking number: AB123456789CD")]
    (is (= :delivered (get-in (scanned confirmed "2026-12-15T12:00:00Z" delivered-message)
                              [:shipments shipment-id :shipment :status])))))

(deftest late-delivered-mail-keeps-newer-shipment-details-test
  (let [shipment-id "tracking:AB123456789CD"
        update-message (fn [message-id sent-at subject body]
                         (assoc out-for-delivery-message
                                :message-id message-id :sent-at sent-at :subject subject
                                :body (str body "\nTracking number: AB123456789CD")))
        renamed (-> (scanned {} "2026-12-12T12:00:00Z" shipped-message)
                    (tracking/confirm-out-for-delivery shipment-id "2026-12-15T10:00:00Z")
                    (scanned "2026-12-15T11:30:00Z"
                             (update-message "message-renamed" "2026-12-15T11:00:00Z"
                                             "Delivery estimate update: Corrected name" "See the details.")))
        delivered (scanned renamed "2026-12-15T12:00:00Z"
                           (update-message "message-delivered" "2026-12-15T09:00:00Z" "Bookstore: update"
                                           "Your package was delivered.\nOrder summary\nOld name"))
        parcel (get-in delivered [:shipments shipment-id :shipment])]
    (is (match? {:status :delivered
                 :status-sent-at "2026-12-15T09:00:00Z"
                 :product-name "Corrected name"
                 :sent-at "2026-12-15T11:00:00Z"}
                parcel))
    (is (nil? (:status-source parcel)))
    (is (nil? (:mail-known-until parcel)))))

(deftest confirm-out-for-delivery-resolves-aliases-and-refuses-unknown-shipments-test
  (let [state (scanned {} "2026-12-12T12:00:00Z"
                       (assoc shipped-message :message-id "message-order" :body "Your order shipped. Order Number: B-1001")
                       shipped-message)]
    (is (match? [{:shipment-id "tracking:AB123456789CD"}]
                (tracking/out-for-delivery-alerts
                 (tracking/confirm-out-for-delivery state "order:bookstore:B-1001" "2026-12-15T13:00:00Z")
                 "2026-12-15T13:00:00Z")))
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"No shipment matches the supplied ID"
                          (tracking/confirm-out-for-delivery state "tracking:UNKNOWN" "2026-12-15T13:00:00Z")))))

(deftest mail-without-a-message-id-is-not-taken-for-another-message-test
  (let [first-parcel (dissoc shipped-message :message-id)
        second-parcel (assoc first-parcel
                             :sent-at "2026-12-12T10:00:00Z"
                             :body "Your order shipped. Tracking number: XY987654321DC. Order Number: B-2002")
        state (tracking/record-messages locales {} [first-parcel second-parcel] "2026-12-12T12:00:00Z")]
    (is (= #{"tracking:AB123456789CD" "tracking:XY987654321DC"}
           (set (keys (:shipments state)))))))

(deftest an-order-update-without-tracking-code-joins-its-only-parcel-test
  (let [order-update (assoc shipped-message
                            :message-id "synthetic-order-only-delivered"
                            :sent-at "2026-12-15T10:00:00Z"
                            :subject "Bookstore: Delivered"
                            :body "Your package was delivered. Order Number: B-1001")
        state (scanned {} "2026-12-15T12:00:00Z" shipped-message order-update)]
    (is (match? {:shipments {"tracking:AB123456789CD" {:shipment {:status :delivered}}}}
                state))
    (is (= 1 (count (:shipments state))))))

(deftest an-order-update-without-tracking-code-keeps-two-parcels-apart-test
  (let [second-parcel (assoc shipped-message
                             :message-id "synthetic-second-parcel-of-order"
                             :sent-at "2026-12-12T10:00:00Z"
                             :body (str/replace (:body shipped-message) "AB123456789CD" "XY987654321DC"))
        order-update (assoc shipped-message
                            :message-id "synthetic-order-only-update"
                            :sent-at "2026-12-13T10:00:00Z"
                            :subject "Bookstore: update"
                            :body "Your order is delayed. Order Number: B-1001")
        state (scanned {} "2026-12-13T12:00:00Z" shipped-message second-parcel order-update)]
    (is (match? {"tracking:AB123456789CD" {:shipment {:status :shipped}}
                 "tracking:XY987654321DC" {:shipment {:status :shipped}}}
                (:shipments state)))))

(defn- reminder-text
  "The pending reminder text for one parcel mail scanned on its own."
  [message]
  (let [state (scanned {} "2026-12-18T12:00:00Z" message)]
    (:what (first (vals (:pending state))))))

(deftest pulse-text-keeps-an-80-character-product-name-and-shortens-a-longer-one-test
  (let [product-message (fn [product-name]
                          {:provider :proton
                           :message-id (str "synthetic-product-" (count product-name))
                           :subject (str "Delivery estimate update: " product-name)
                           :sent-at "2026-12-18T10:00:00Z"
                           :from {:name "Example Market" :email "orders@example.test"}
                           :body "Your package was delivered.\nOrder # 112-0000000-0000001"})
        exact-name (apply str (repeat 80 "a"))
        long-name (str (apply str (repeat 79 "b")) "cdefg")]
    (testing "a name at the limit stays whole"
      (is (= (str "Example Market order 112-0000000-0000001: " exact-name ". Delivered.")
             (reminder-text (product-message exact-name)))))
    (testing "a longer name keeps its first 79 characters and an ellipsis"
      (is (= (str "Example Market order 112-0000000-0000001: " (apply str (repeat 79 "b")) "…. Delivered.")
             (reminder-text (product-message long-name)))))))

(deftest pulse-text-keeps-300-characters-and-shortens-a-longer-reminder-test
  (let [details " order B-1001: Shipped. Tracking: AB123456789CD. Estimated delivery: 2026-12-15."
        merchant-of-length (fn [n] (str "M" (apply str (repeat (dec n) "x"))))
        exact-merchant (merchant-of-length (- 300 (count details)))
        long-merchant (merchant-of-length (- 301 (count details)))
        from-merchant (fn [merchant] (assoc shipped-message :from {:name merchant :email "orders@example.test"}))]
    (testing "a reminder at the limit stays whole"
      (is (= (str exact-merchant details)
             (reminder-text (from-merchant exact-merchant)))))
    (testing "a longer reminder keeps its first 299 characters and an ellipsis"
      (is (= (str (subs (str long-merchant details) 0 299) "…")
             (reminder-text (from-merchant long-merchant)))))))

(def ^:private tracking-only-message
  (assoc shipped-message
         :message-id "synthetic-tracking-only"
         :body "Your order shipped. Tracking number: AB123456789CD."))

(def ^:private order-only-message
  (assoc shipped-message
         :message-id "synthetic-order-only"
         :sent-at "2026-12-12T08:00:00Z"
         :subject "Order #B-1001 confirmed"
         :body "Thank you for your order!"))

(def ^:private linking-message
  (assoc shipped-message :message-id "synthetic-linking" :sent-at "2026-12-13T09:00:00Z"))

(deftest consolidation-keeps-the-latest-pulse-acknowledgement-test
  (let [acknowledged (-> (scanned {} "2026-12-12T10:00:00Z" tracking-only-message order-only-message)
                         (tracking/acknowledge-pulse "tracking:AB123456789CD" {:id "pulse-tracking"}
                                                     "2026-12-12T10:01:00Z" "UTC")
                         (tracking/acknowledge-pulse "order:bookstore:B-1001" {:id "pulse-order"}
                                                     "2026-12-12T11:01:00Z" "UTC"))
        consolidated (scanned acknowledged "2026-12-13T12:00:00Z" linking-message)]
    (is (= ["tracking:AB123456789CD"] (keys (:shipments consolidated))))
    (is (match? {:id "pulse-order" :acknowledged-at "2026-12-12T11:01:00Z"}
                (get-in consolidated [:shipments "tracking:AB123456789CD" :last-pulse])))))

(deftest consolidation-keeps-the-earliest-pending-reminder-time-test
  (let [both-pending (-> (scanned {} "2026-12-12T10:00:00Z" tracking-only-message)
                         (scanned "2026-12-12T11:00:00Z" order-only-message))
        consolidated (scanned both-pending "2026-12-13T12:00:00Z" linking-message)]
    (is (match? {"tracking:AB123456789CD" {:created-at "2026-12-12T10:00:00Z"}}
                (:pending consolidated)))
    (is (= 1 (count (:pending consolidated))))))

(deftest a-legacy-out-for-delivery-notice-is-marked-alerted-at-its-acknowledgement-test
  (let [shipment-id "tracking:AB123456789CD"
        legacy (-> (tracking/acknowledge-pulse (scanned {} "2026-12-15T13:00:00Z" out-for-delivery-message)
                                               shipment-id {:id "pulse-1"} "2026-12-15T13:01:00Z" "UTC")
                   (update-in [:shipments shipment-id] dissoc :out-for-delivery-alerted-at))
        rescanned (scanned legacy "2026-12-15T15:00:00Z" out-for-delivery-message)]
    (is (= "2026-12-15T13:01:00Z"
           (get-in rescanned [:shipments shipment-id :out-for-delivery-alerted-at])))))

(deftest an-order-stored-before-aliases-existed-still-resolves-after-consolidation-test
  (let [legacy (update-in (scanned {} "2026-12-12T10:00:00Z" order-only-message)
                          [:shipments "order:bookstore:B-1001"] dissoc :shipment-aliases)
        consolidated (scanned legacy "2026-12-13T12:00:00Z" linking-message)
        confirmed (tracking/confirm-delivery consolidated "order:bookstore:B-1001" "2026-12-15T09:00:00Z")]
    (is (match? {:status :delivered :status-source :user-confirmed}
                (get-in confirmed [:shipments "tracking:AB123456789CD" :shipment])))))

(deftest scanned-state-carries-schema-version-1-test
  (is (= 1 (:version (scanned {} "2026-12-12T12:00:00Z" shipped-message)))))
