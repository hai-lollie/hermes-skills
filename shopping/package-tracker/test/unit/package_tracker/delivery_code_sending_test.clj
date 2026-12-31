(ns package-tracker.delivery-code-sending-test
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test :refer [match?]]
            [package-tracker.logic.delivery-code :as delivery-code]
            [package-tracker.logic.tracking :as tracking]))

(def ^:private timezone "America/Sao_Paulo")

(def ^:private locales
  (mapv #(assoc (edn/read-string (slurp (str "src/package_tracker/" % ".edn"))) :timezone timezone)
        ["en_us" "pt_br"]))

(def ^:private lamp-id "order:amazon.com.br:701-0000000-0000001")

(def ^:private tea-id "order:mercado livre:2000000000000001/2000000000000002")

(def ^:private tea
  {:merchant "Mercado Livre" :order-id "2000000000000001/2000000000000002" :product-name "Green tea"
   :status :order-confirmed :sent-at "2027-01-02T12:00:00Z"})

(def ^:private tracking-tea
  (tracking/add-parcel {} tea))

(defn- lamp-mail [code sent-at]
  {:provider "shop" :message-id (str "lamp-" code) :sent-at sent-at :from {:name "Amazon.com.br"}
   :subject "Em rota de entrega: “Example Lamp”"
   :body (str "Seu pacote está em rota de entrega! Pedido nº 701-0000000-0000001 Rastrear pacote "
              "Sua senha de recebimento é " code " Example Lamp")})

(def ^:private tea-mail
  {:provider "shop" :message-id "tea" :sent-at "2027-01-02T12:00:01Z" :from {:name "Mercado Livre"}
   :subject "Sua compra tem uma palavra-chave" :body "Palavra-chave: JARDIM Rastrear envio"
   :links ["https://shop.example/help"
           "https://market.example/my_purchases/2000000000000001/status?packId=2000000000000002"]})

(defn- scanned [state messages now]
  (-> (tracking/record-messages locales state (map #(delivery-code/without-codes locales %) messages) now)
      (delivery-code/record-mailed-codes locales messages timezone now)))

(defn- due [state now]
  (delivery-code/due-codes state timezone now))

(defn- told [state now]
  (reduce (fn [told-state {:keys [shipment-id code-id]}]
            (delivery-code/acknowledge-code told-state shipment-id code-id timezone now))
          state
          (due state now)))

(defn- on-page [state status code now]
  (-> (tracking/record-page state tea-id {:status status} now)
      (delivery-code/record-page-code tea-id {:status status :delivery-code code} timezone now)))

(deftest a-code-mailed-on-the-delivery-day-is-sent-once-and-only-that-day-test
  (let [mail (lamp-mail "012345" "2027-01-05T11:08:00Z")
        state (scanned {} [mail] "2027-01-05T13:00:00Z")]
    (is (match? [{:shipment-id lamp-id :occasion :delivery-day
                  :what #"^Delivery code 012345\. Amazon\.com\.br order 701-0000000-0000001: .*Out for delivery"}]
                (due state "2027-01-05T13:00:00Z")))
    (testing "one message answers the out-for-delivery alert too"
      (is (match? {:pending empty? :shipments {lamp-id {:out-for-delivery-alerted-at "2027-01-05T13:01:00Z"}}}
                  (told state "2027-01-05T13:01:00Z"))))
    (testing "the same mail read again is not news"
      (is (= [] (-> (told state "2027-01-05T13:01:00Z")
                    (scanned [mail] "2027-01-05T18:00:00Z")
                    (due "2027-01-05T18:00:00Z")))))
    (testing "it holds until local midnight, which is after midnight in UTC"
      (is (= 1 (count (due state "2027-01-06T02:59:00Z"))))
      (is (= [] (due state "2027-01-06T03:00:00Z"))))
    (testing "an old mail found late never gives an expired code"
      (is (= [] (due (scanned {} [mail] "2027-01-20T13:00:00Z") "2027-01-20T13:00:00Z"))))))

(deftest two-codes-of-one-order-on-one-day-are-both-sent-test
  (let [first-mail (lamp-mail "543210" "2027-01-05T10:00:00Z")
        second-mail (lamp-mail "012345" "2027-01-05T11:00:00Z")
        now "2027-01-05T13:00:00Z"]
    (testing "read together, in any order, because each may open another package"
      (doseq [messages [[first-mail second-mail] [second-mail first-mail]]]
        (is (match? [{:what #"^Delivery code 012345 or 543210\. "}] (due (scanned {} messages now) now)))))
    (testing "a second code after the first was sent is news, and reading both again is not"
      (let [first-told (told (scanned {} [first-mail] "2027-01-05T10:30:00Z") "2027-01-05T10:31:00Z")
            both (scanned first-told [first-mail second-mail] now)]
        (is (match? [{:what #"^Delivery code 012345 or 543210\. "}] (due both now)))
        (is (= [] (due (scanned (told both now) [second-mail first-mail] now) now)))))))

(deftest a-later-code-replaces-one-of-another-day-test
  (let [first-mail (lamp-mail "543210" "2027-01-05T10:00:00Z")
        second-mail (lamp-mail "012345" "2027-01-06T10:00:00Z")
        state (told (scanned {} [first-mail] "2027-01-05T10:30:00Z") "2027-01-05T10:31:00Z")]
    (doseq [messages [[first-mail second-mail] [second-mail first-mail]]]
      (is (match? [{:what #"^Delivery code 012345\. "}]
                  (due (scanned state messages "2027-01-06T13:00:00Z") "2027-01-06T13:00:00Z"))))))

(deftest a-word-changed-on-the-page-replaces-the-mailed-one-test
  (let [state (scanned tracking-tea [tea-mail] "2027-01-02T13:00:00Z")
        changed (on-page state :in-transit "castelo" "2027-01-02T14:00:00Z")
        mailed (fn [word sent-at] (assoc tea-mail :message-id word :sent-at sent-at :body (str "Palavra-chave: " word)))
        words #(map :what (due % "2027-01-02T18:00:00Z"))]
    (is (match? [#"^Delivery code CASTELO\. "] (words (scanned changed [tea-mail] "2027-01-02T18:00:00Z")))
        "reading the older mail again does not bring the old word back")
    (is (match? [#"^Delivery code JARDIM\. "]
                (words (-> (on-page state :in-transit "jardim" "2027-01-02T15:00:00Z")
                           (scanned [(mailed "CASTELO" "2027-01-02T14:00:00Z")] "2027-01-02T18:00:00Z"))))
        "a page that confirms the word counts as newer than a mail sent before it")
    (testing "two words of the same moment are both sent, whatever order their files are read in"
      (let [mails [(mailed "PONTE" "2027-01-02T16:00:00Z") (mailed "CASTELO" "2027-01-02T16:00:00Z")]]
        (doseq [ordered [mails (reverse mails)]]
          (is (match? [#"^Delivery code CASTELO or PONTE\. "]
                      (words (scanned state ordered "2027-01-02T18:00:00Z")))))))))

(deftest a-code-known-early-is-sent-when-found-and-again-on-the-delivery-day-test
  (let [found (scanned tracking-tea [tea-mail] "2027-01-02T13:00:00Z")
        first-told (told found "2027-01-02T13:01:00Z")
        waiting (on-page first-told :in-transit "jardim" "2027-01-03T13:00:00Z")
        arriving (on-page waiting :out-for-delivery "jardim" "2027-01-04T13:00:00Z")
        second-told (told arriving "2027-01-04T13:01:00Z")]
    (is (match? [{:shipment-id tea-id :occasion :found
                  :what #"^Delivery code JARDIM\. Mercado Livre order .*Green tea"}]
                (due found "2027-01-02T13:00:00Z")))
    (is (= [] (due first-told "2027-01-02T18:00:00Z")))
    (is (= [] (due waiting "2027-01-03T13:00:00Z")) "the page's lower case is the same word")
    (is (match? [{:shipment-id tea-id :occasion :delivery-day}] (due arriving "2027-01-04T13:00:00Z")))
    (is (= [] (due (on-page second-told :out-for-delivery "jardim" "2027-01-04T18:00:00Z") "2027-01-04T18:00:00Z")))
    (testing "a second delivery day after a failed attempt sends it again"
      (is (match? [{:occasion :delivery-day}]
                  (-> second-told
                      (on-page :delivery-attempt "jardim" "2027-01-04T22:00:00Z")
                      (on-page :out-for-delivery "jardim" "2027-01-05T13:00:00Z")
                      (due "2027-01-05T13:00:00Z")))))))

(deftest a-word-holds-until-delivery-and-digits-hold-for-their-day-test
  (testing "a word first read on the delivery day survives a failed attempt whose page no longer shows it"
    (is (match? [{:occasion :delivery-day :what #"^Delivery code JARDIM\."}]
                (-> tracking-tea
                    (on-page :out-for-delivery "jardim" "2027-01-04T13:00:00Z")
                    (told "2027-01-04T13:01:00Z")
                    (on-page :delivery-attempt nil "2027-01-04T22:00:00Z")
                    (on-page :out-for-delivery nil "2027-01-05T13:00:00Z")
                    (due "2027-01-05T13:00:00Z")))))
  (testing "digits end with their day whatever the status was, and a page that still shows them renews them"
    (doseq [status [:in-transit :out-for-delivery :delivery-attempt]
            :let [state (on-page tracking-tea status "012345" "2027-01-04T22:00:00Z")]]
      (is (= 1 (count (due state "2027-01-05T02:59:00Z"))) status)
      (is (= [] (due state "2027-01-05T03:00:00Z")) status)
      (is (= 1 (count (due (on-page state status "012345" "2027-01-05T13:00:00Z") "2027-01-05T13:00:00Z"))) status)))
  (testing "mailed digits without a delivery status end with their day too"
    (let [mail (assoc (lamp-mail "012345" "2027-01-05T11:08:00Z") :subject "Seu pedido"
                      :body (str "Pedido nº 701-0000000-0000001. Seu pedido está a caminho. "
                                 "Sua senha de recebimento é 012345"))]
      (is (= [1 0] (mapv #(count (due (scanned {} [mail] %) %)) ["2027-01-05T13:00:00Z" "2027-01-06T13:00:00Z"]))))))

(deftest an-unchanged-page-on-the-next-day-is-a-new-delivery-day-test
  (is (match? [{:occasion :delivery-day}]
              (-> tracking-tea
                  (on-page :out-for-delivery "jardim" "2027-01-04T13:00:00Z")
                  (told "2027-01-04T13:01:00Z")
                  (on-page :out-for-delivery "jardim" "2027-01-05T13:00:00Z")
                  (due "2027-01-05T13:00:00Z")))))

(deftest an-old-delivery-day-is-not-announced-again-test
  (let [state (-> tracking-tea
                  (on-page :in-transit "jardim" "2027-01-02T13:00:00Z")
                  (told "2027-01-02T13:01:00Z")
                  (on-page :out-for-delivery nil "2027-01-04T13:00:00Z"))]
    (is (match? [{:occasion :delivery-day}] (due state "2027-01-04T13:00:00Z")))
    (is (= [] (due state "2027-01-06T13:00:00Z")))))

(deftest a-page-without-a-code-keeps-the-known-one-test
  (is (match? [{:what #"JARDIM"}]
              (-> tracking-tea
                  (on-page :in-transit "jardim" "2027-01-03T13:00:00Z")
                  (on-page :in-transit nil "2027-01-03T18:00:00Z")
                  (due "2027-01-03T18:00:00Z")))))

(deftest a-finished-parcel-forgets-its-code-test
  (let [state (told (scanned tracking-tea [tea-mail] "2027-01-02T13:00:00Z") "2027-01-02T13:01:00Z")
        confirmed (tracking/confirm-delivery state tea-id "2027-01-04T15:00:00Z")]
    (testing "nothing is due, and the next scan removes the word although its mail is still there"
      (is (= [] (due confirmed "2027-01-04T15:00:00Z")))
      (is (not (str/includes? (pr-str (scanned confirmed [tea-mail] "2027-01-04T18:00:00Z")) "JARDIM"))))
    (testing "a page that shows the delivery removes it at once, although it still shows the word"
      (is (not (str/includes? (str/upper-case (pr-str (on-page state :delivered "jardim" "2027-01-04T15:00:00Z")))
                              "JARDIM"))))))

(deftest a-code-is-never-placed-on-a-guessed-parcel-test
  (let [now "2027-01-02T13:00:00Z"
        link #(str "https://market.example/my_purchases/" %1 "/status?packId=" %2)
        tea-link (link "2000000000000001" "2000000000000002")
        socks (assoc tea :order-id "2000000000000003/2000000000000004" :product-name "Socks")
        state (reduce tracking/add-parcel {} [tea socks])
        placed (fn [& links] (mapv :shipment-id (due (scanned state [(assoc tea-mail :links (vec links))] now) now)))]
    (testing "a mail of an order that is not tracked"
      (is (= {} (:shipments (scanned {} [tea-mail] now)))))
    (testing "links that name no parcel, another value or two parcels"
      (doseq [links [["https://shop.example/help"]
                     [(link "2000000000000001" "200000000000000200000")]
                     [(link "2000000000000001" "2000000000000002A")]
                     [tea-link (link "2000000000000003" "2000000000000004")]]]
        (is (= [] (apply placed links)) links)))
    (testing "one parcel linked twice, or with other parameters around it"
      (doseq [links [[tea-link tea-link]
                     [(str tea-link "&source=mail")]
                     [(str tea-link "#top")]
                     [(str "https://market.example/my_purchases/2000000000000001/status"
                           "?source=mail&packId=2000000000000002")]]]
        (is (= [tea-id] (apply placed links)) links)))))

(deftest a-code-mail-that-only-names-its-order-finds-the-parcel-test
  (let [now "2027-01-05T13:00:00Z"
        parcel (fn [code] {:merchant "Amazon.com.br" :order-id "701-0000000-0000001" :tracking-code code
                           :status :shipped :sent-at "2027-01-04T12:00:00Z"})
        mail (assoc (lamp-mail "012345" "2027-01-05T11:08:00Z") :subject "Seu pedido"
                    :body "Pedido nº 701-0000000-0000001. Sua senha de recebimento é 012345")
        due-with (fn [& codes]
                   (mapv :shipment-id
                         (due (scanned (reduce tracking/add-parcel {} (map parcel codes)) [mail] now) now)))]
    (is (= ["tracking:AA000000001"] (due-with "AA000000001")))
    (is (= [] (due-with "AA000000001" "AA000000002")) "two parcels of the order leave it open which one")))

(deftest merged-parcels-keep-every-valid-code-test
  (let [order {:merchant "Amazon.com.br" :order-id "701-0000000-0000001"
               :status :shipped :sent-at "2027-01-04T08:00:00Z"}
        parcel {:merchant "Courier" :tracking-code "AA000000001" :status :shipped :sent-at "2027-01-04T08:00:00Z"}
        with-code (fn [state shipment-id code at]
                    (delivery-code/record-page-code state shipment-id {:delivery-code code} timezone at))
        joining {:provider "shop" :message-id "join" :sent-at "2027-01-05T13:00:00Z" :from {:name "Amazon.com.br"}
                 :subject "Seu pacote"
                 :body "Pedido nº 701-0000000-0000001 está a caminho. Código de rastreio: AA000000001"}
        now "2027-01-05T14:00:00Z"]
    (doseq [[order-code order-at parcel-code parcel-at text]
            [["222222" "2027-01-05T12:00:00Z" "111111" "2027-01-05T10:00:00Z" #"^Delivery code 111111 or 222222\. "]
             ["castelo" "2027-01-05T12:00:00Z" "jardim" "2027-01-05T10:00:00Z" #"^Delivery code CASTELO\. "]
             ["castelo" "2027-01-05T10:00:00Z" "jardim" "2027-01-05T12:00:00Z" #"^Delivery code JARDIM\. "]]
            :let [separate (-> (reduce tracking/add-parcel {} [order parcel])
                               (with-code "tracking:AA000000001" parcel-code parcel-at)
                               (with-code lamp-id order-code order-at))]]
      (is (match? [{:shipment-id "tracking:AA000000001" :what text}] (due (scanned separate [joining] now) now)))
      (is (= [] (due (scanned (told separate now) [joining] now) now)) "what was sent for either stays sent"))))

(deftest a-linked-mail-with-shipping-news-still-finds-its-parcel-test
  (let [now "2027-01-04T13:00:00Z"
        mail (assoc tea-mail :sent-at now :body "Sua compra está a caminho. Palavra-chave: JARDIM.")]
    (is (match? [{:shipment-id tea-id :what #"^Delivery code JARDIM\. "}]
                (due (scanned tracking-tea [mail] now) now)))
    (testing "the shop may be named only in the subject"
      (is (match? [{:shipment-id tea-id}]
                  (due (scanned tracking-tea
                                [(assoc mail :from {:email "orders@example.invalid"} :body "Palavra-chave: JARDIM."
                                        :subject "Mercado Livre: sua compra")]
                                now)
                       now))))
    (testing "the link decides against another parcel's tracking code in the text"
      (let [state (reduce tracking/add-parcel {}
                          [(assoc tea :tracking-code "AA000000001")
                           (assoc tea :tracking-code "BB000000002" :order-id "2000000000000003/2000000000000004")])
            conflicting (assoc mail :body "Código de rastreio: BB000000002. Palavra-chave: JARDIM.")]
        (is (match? [{:shipment-id "tracking:AA000000001"}] (due (scanned state [conflicting] now) now)))))))

(deftest digits-and-a-word-of-one-mail-have-their-own-lifetimes-test
  (let [mail (assoc (lamp-mail "012345" "2027-01-04T13:00:00Z") :message-id "lamp" :subject "Seu pedido"
                    :body (str "Pedido nº 701-0000000-0000001. Seu pedido está a caminho. "
                               "Sua senha de recebimento é 012345. Palavra-chave: JARDIM."))
        state (scanned {} [mail] "2027-01-04T14:00:00Z")
        next-day (scanned state [] "2027-01-05T13:00:00Z")
        renewed (scanned state [(lamp-mail "543210" "2027-01-05T11:00:00Z")] "2027-01-05T13:00:00Z")]
    (is (match? [{:what #"^Delivery code 012345 or JARDIM\. "}] (due state "2027-01-04T14:00:00Z")))
    (is (match? [{:what #"^Delivery code JARDIM\. "}] (due state "2027-01-05T13:00:00Z")))
    (is (not (str/includes? (pr-str next-day) "012345")) "expired digits are forgotten")
    (is (match? [{:what #"^Delivery code 543210 or JARDIM\. "}] (due renewed "2027-01-05T13:00:00Z"))
        "new digits replace the old ones and leave the word")))

(deftest a-word-split-between-subject-and-body-is-no-status-test
  (let [now "2027-01-05T13:00:00Z"
        mail (assoc tea-mail :links [] :from {:name "Amazon.com.br"} :sent-at now :subject "Palavra-chave:"
                    :body (str "ENTREGUE. Pedido nº 701-0000000-0000001. Sua compra está a caminho. "
                               "Código de rastreio: AA000000001."))]
    (is (match? [{:shipment-id "tracking:AA000000001" :what #"^Delivery code ENTREGUE\. .*In transit"}]
                (due (scanned {} [mail] now) now)))))

(deftest only-the-codes-of-today-are-recorded-as-sent-test
  (let [next-day "2027-01-05T13:00:00Z"
        state (-> tracking-tea
                  (on-page :in-transit "012345" "2027-01-04T13:00:00Z")
                  (on-page :in-transit "jardim" "2027-01-04T13:00:00Z")
                  (told next-day))]
    (is (= {:codes #{"JARDIM"}} (get-in state [:shipments tea-id :delivery-code-told])))
    (is (= [] (due state next-day)))))

(deftest digits-of-any-script-end-with-their-day-test
  (let [state (on-page tracking-tea :in-transit "０１２３４５" "2027-01-04T13:00:00Z")]
    (is (= [1 0] (mapv #(count (due state %)) ["2027-01-04T14:00:00Z" "2027-01-05T13:00:00Z"])))))

(deftest a-long-list-of-codes-is-never-cut-test
  (let [codes (mapv #(format "%06d" %) (range 1 41))
        state (reduce #(on-page %1 :out-for-delivery %2 "2027-01-04T13:00:00Z") tracking-tea codes)
        text (:what (first (due state "2027-01-04T13:00:00Z")))]
    (is (every? #(str/includes? text %) codes))
    (is (str/starts-with? text (str "Delivery code " (str/join " or " codes) ". ")))))

(deftest a-merge-never-hides-a-delivery-day-test
  (let [order {:merchant "Amazon.com.br" :order-id "701-0000000-0000001"
               :status :shipped :sent-at "2027-01-04T08:00:00Z"}
        parcel {:merchant "Courier" :tracking-code "AA000000001" :status :shipped :sent-at "2027-01-04T08:00:00Z"}
        read-page (fn [state shipment-id status code at]
                    (-> (tracking/record-page state shipment-id {:status status} at)
                        (delivery-code/record-page-code shipment-id {:delivery-code code} timezone at)))
        joining {:provider "shop" :message-id "join" :sent-at "2027-01-05T14:00:00Z" :from {:name "Amazon.com.br"}
                 :subject "Seu pacote" :body (str "Pedido nº 701-0000000-0000001 está em rota de entrega. "
                                                  "Código de rastreio: AA000000001")}
        separate (-> (reduce tracking/add-parcel {} [order parcel])
                     (read-page lamp-id :out-for-delivery "222222" "2027-01-05T13:00:00Z"))
        merged-after (fn [status]
                       (-> separate
                           (read-page "tracking:AA000000001" status "111111" "2027-01-05T13:00:00Z")
                           (told "2027-01-05T13:01:00Z")
                           (scanned [joining] "2027-01-05T14:01:00Z")
                           (due "2027-01-05T14:01:00Z")))]
    (is (match? [{:occasion :delivery-day :what #"^Delivery code 111111 or 222222\. "}] (merged-after :in-transit))
        "one of the codes was only told as found, so both are told on the delivery day")
    (is (= [] (merged-after :out-for-delivery))
        "both were told on this delivery day, so nothing is told again")))

(deftest a-merge-repeats-nothing-that-was-told-today-test
  (let [order {:merchant "Amazon.com.br" :order-id "701-0000000-0000001"
               :status :shipped :sent-at "2027-01-03T08:00:00Z"}
        parcel {:merchant "Courier" :tracking-code "AA000000001" :status :shipped :sent-at "2027-01-03T08:00:00Z"}
        parcel-id "tracking:AA000000001"
        read-page (fn [state shipment-id status code at]
                    (-> (tracking/record-page state shipment-id {:status status} at)
                        (delivery-code/record-page-code shipment-id {:delivery-code code} timezone at)))
        joining {:provider "shop" :message-id "join" :sent-at "2027-01-05T14:00:00Z" :from {:name "Amazon.com.br"}
                 :subject "Seu pacote" :body (str "Pedido nº 701-0000000-0000001 está em rota de entrega. "
                                                  "Código de rastreio: AA000000001")}
        separate (reduce tracking/add-parcel {} [order parcel])
        merged-due (fn [state] (due (scanned state [joining] "2027-01-05T14:01:00Z") "2027-01-05T14:01:00Z"))]
    (testing "an older word that the merge drops does not make the told one due again"
      (is (= [] (-> separate
                    (read-page lamp-id :in-transit "jardim" "2027-01-04T13:00:00Z")
                    (told "2027-01-04T13:01:00Z")
                    (read-page parcel-id :out-for-delivery "castelo" "2027-01-05T13:00:00Z")
                    (told "2027-01-05T13:01:00Z")
                    merged-due))))
    (testing "digits of an earlier day do not either"
      (is (= [] (-> separate
                    (read-page lamp-id :in-transit "012345" "2027-01-04T13:00:00Z")
                    (told "2027-01-04T13:01:00Z")
                    (tracking/record-page parcel-id {:status :out-for-delivery} "2027-01-05T13:00:00Z")
                    (assoc-in [:shipments parcel-id :delivery-code]
                              {:words {:codes #{"CASTELO"} :seen-at "2027-01-05T13:00:00Z"}})
                    (told "2027-01-05T13:01:00Z")
                    merged-due))))))

(deftest an-acknowledgement-names-the-message-that-was-sent-test
  (let [state (scanned tracking-tea [tea-mail] "2027-01-02T13:00:00Z")
        refusal (fn [work] (try {:returned (work)} (catch clojure.lang.ExceptionInfo refused (ex-data refused))))
        code-id (fn [state now] (:code-id (first (due state now))))
        acknowledge (fn [state id now] (refusal #(delivery-code/acknowledge-code state tea-id id timezone now)))
        found-id (code-id state "2027-01-02T13:00:00Z")
        arriving (on-page state :out-for-delivery "jardim" "2027-01-04T13:00:00Z")
        arriving-id (code-id arriving "2027-01-04T13:00:00Z")]
    (testing "another word, product or delivery day is another message"
      (doseq [[changed id now] [[(on-page state :in-transit "castelo" "2027-01-02T14:00:00Z") found-id
                                 "2027-01-02T14:01:00Z"]
                                [(tracking/record-page arriving tea-id {:status :out-for-delivery :product "Black tea"}
                                                       "2027-01-04T14:00:00Z")
                                 arriving-id "2027-01-04T14:01:00Z"]
                                [(on-page arriving :out-for-delivery "jardim" "2027-01-05T13:00:00Z") arriving-id
                                 "2027-01-05T13:01:00Z"]]]
        (is (match? {:reason :code-changed :problems [[:code-id string?]]} (acknowledge changed id now)))))
    (is (match? {:returned map?} (acknowledge state found-id "2027-01-03T13:00:00Z"))
        "a word found on one day can be acknowledged after midnight")
    (is (match? {:reason :nothing-pending :problems [[:shipment-id string?]]}
                (acknowledge tracking-tea found-id "2027-01-02T14:01:00Z")))
    (is (match? {:reason :unknown-shipment}
                (refusal #(delivery-code/acknowledge-code state "order:x:1" found-id timezone
                                                          "2027-01-02T14:01:00Z"))))))

(deftest only-a-delivery-day-message-answers-the-alert-test
  (let [state (-> tracking-tea
                  (on-page :in-transit "jardim" "2027-01-03T13:00:00Z")
                  (on-page :out-for-delivery nil "2027-01-03T23:00:00Z"))]
    (is (= #{tea-id} (delivery-code/told-by-code state timezone "2027-01-04T01:00:00Z")))
    (testing "after midnight the word is still sent, but it no longer stands for yesterday's alert"
      (is (match? [{:occasion :found}] (due state "2027-01-04T13:00:00Z")))
      (is (= #{} (delivery-code/told-by-code state timezone "2027-01-04T13:00:00Z")))
      (is (= [tea-id] (keys (:pending (told state "2027-01-04T13:00:00Z"))))))))

(deftest a-code-stays-out-of-every-ordinary-field-test
  (let [now "2027-01-05T13:00:00Z"
        ordinary (fn [state] (pr-str (update-in state [:shipments lamp-id] dissoc :delivery-code)))]
    (doseq [[subject body]
            [["Sua senha de recebimento é 012345"
              "Transportadora: Example Express Sua senha de recebimento é 012345"]
             ["Sua senha de recebimento é" "012345 Transportadora: Example Express"]
             ["Seu pacote 012345" "Sua senha de recebimento é 012345. Transportadora: Example Express (012345)"]]
            :let [mail (assoc (lamp-mail "012345" "2027-01-05T11:08:00Z") :message-id "lamp" :subject subject
                              :body (str body "\nPedido nº 701-0000000-0000001. Seu pacote está em rota de entrega."))
                  state (scanned {} [mail] now)]]
      (is (match? [{:what #"^Delivery code 012345\. "}] (due state now)) subject)
      (is (not (str/includes? (ordinary state) "012345")) subject)
      (is (match? {:status :out-for-delivery :carrier #"^Example Express"}
                  (get-in state [:shipments lamp-id :shipment]))
          subject))
    (testing "digits inside an order ID are not the code"
      (let [mail (assoc (lamp-mail "000000" "2027-01-05T11:08:00Z") :message-id "lamp")
            segment (assoc mail :body (str "Pedido nº 701-012345-0000001. Seu pacote está em rota de entrega. "
                                           "Sua senha de recebimento é 012345."))]
        (is (= [lamp-id] (keys (:shipments (scanned {} [mail] now)))))
        (is (= ["order:amazon.com.br:701-012345-0000001"] (keys (:shipments (scanned {} [segment] now)))))))))

(deftest a-code-that-is-an-ordinary-word-leaves-the-status-alone-test
  (let [now "2027-01-05T13:00:00Z"
        tracked (tracking/add-parcel {} (assoc tea :tracking-code "AA000000001" :status :in-transit))
        known (-> tracked
                  (delivery-code/record-page-code "tracking:AA000000001" {:delivery-code "rota"} timezone
                                                  "2027-01-04T12:00:00Z")
                  (told "2027-01-04T12:01:00Z"))
        mail (assoc tea-mail :sent-at now :subject "Sua compra"
                    :body (str "Sua compra está em ROTA de entrega. Código de rastreio: AA000000001. "
                               "Palavra-chave: ROTA."))]
    (is (match? [{:occasion :delivery-day :what #"^Delivery code ROTA\. .*Out for delivery"}]
                (due (scanned known [mail] now) now)))))

(deftest a-long-product-name-never-cuts-the-code-test
  (let [state (scanned (tracking/add-parcel {} (assoc tea :product-name (apply str (repeat 400 "x"))
                                                      :carrier (apply str (repeat 300 "y"))))
                       [tea-mail] "2027-01-02T13:00:00Z")
        text (:what (first (due state "2027-01-02T13:00:00Z")))]
    (is (str/starts-with? text "Delivery code JARDIM. "))
    (is (= 300 (count text)))
    (is (str/ends-with? text "…"))))

(deftest an-expired-code-is-forgotten-by-the-next-scan-test
  (let [state (scanned {} [(lamp-mail "012345" "2027-01-05T11:08:00Z")] "2027-01-05T13:00:00Z")
        kept? #(some? (get-in % [:shipments lamp-id :delivery-code]))]
    (is (kept? (scanned state [] "2027-01-06T02:59:00Z")))
    (is (not (kept? (scanned state [] "2027-01-06T03:00:00Z"))))))

(deftest a-message-that-just-fits-is-sent-whole-test
  (let [text-with (fn [carrier-length]
                    (-> (tracking/add-parcel {} (assoc tea :carrier (apply str (repeat carrier-length "y"))))
                        (scanned [tea-mail] "2027-01-02T13:00:00Z")
                        (due "2027-01-02T13:00:00Z") first :what))
        fitting (- 300 (count (text-with 1)) -1)]
    (is (= [300 \.] ((juxt count last) (text-with fitting))))
    (is (= [300 \…] ((juxt count last) (text-with (inc fitting)))))))
