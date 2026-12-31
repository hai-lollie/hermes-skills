(ns package-tracker.mail-test
  (:require [clojure.test :refer [deftest is testing]]
            [package-tracker.logic.mail :as mail]))

(def ^:private canonical
  {:provider :proton
   :mailbox "All Mail"
   :envelope-id "41"
   :message-id "<synthetic-order@example.invalid>"
   :thread-id nil
   :sent-at "2026-12-12T10:00:00Z"
   :from {:name "Synthetic Shop" :email "shop@example.invalid"}
   :to [{:name nil :email "owner@example.invalid"}]
   :cc []
   :subject "Seu pedido foi enviado"
   :headers {"list-id" "<orders.example.invalid>"}
   :text "Código de rastreio: BR123456789AA"
   :html "<p>ignored when text exists</p>"
   :body nil
   :parts [{:id "2" :role "attachment" :mime "application/pdf"}]})

(deftest tracker-message-keeps-only-tracking-fields-test
  (testing "a canonical message becomes the tracker's normalized mail, without recipients or headers"
    (is (= {:provider :proton
            :mailbox "All Mail"
            :message-id "<synthetic-order@example.invalid>"
            :sent-at "2026-12-12T10:00:00Z"
            :from {:name "Synthetic Shop" :email "shop@example.invalid"}
            :subject "Seu pedido foi enviado"
            :body "Código de rastreio: BR123456789AA"}
           (mail/tracker-message canonical)))))

(deftest tracker-message-body-choice-test
  (testing "without text, the HTML body is stripped to plain text"
    (is (= "Saiu para entrega & chega hoje"
           (:body (mail/tracker-message
                   (assoc canonical :text nil
                          :html "<style>p{}</style><p>Saiu para&nbsp;entrega &amp; chega hoje</p><script>x()</script>"))))))
  (testing "a blank text part does not hide the HTML body"
    (is (= "Pedido enviado" (:body (mail/tracker-message (assoc canonical :text " " :html "<p>Pedido enviado</p>"))))))
  (testing "a plain fallback body is used before HTML"
    (is (= "Fallback body" (:body (mail/tracker-message (assoc canonical :text nil :body "Fallback body"))))))
  (testing "a message without any body keeps an empty one"
    (is (= "" (:body (mail/tracker-message (assoc canonical :text nil :html nil)))))))

(deftest tracker-message-identity-fallback-test
  (testing "a message without a Message-ID is identified by its provider envelope id"
    (is (= "41" (:message-id (mail/tracker-message (assoc canonical :message-id nil)))))))

(deftest tracker-message-keeps-short-page-links-test
  (testing "the page addresses of an HTML mail are kept once each, without long redirects or other schemes"
    (is (= ["https://shop.example/orders/1?parcel=2" "https://shop.example/help"]
           (:links (mail/tracker-message
                    (assoc canonical :html (str "<a href=\"https://shop.example/orders/1?parcel=2\">Track</a>"
                                                "<a href='https://shop.example/help'>Help</a>"
                                                "<a href=\"https://shop.example/orders/1?parcel&#x3D;2\">Encoded</a>"
                                                "<a href=\"https://shop.example/orders/1?parcel=2\">Again</a>"
                                                "<a href=\"mailto:shop@example.invalid\">Mail</a>"
                                                "<a href=\"https://shop.example/" (apply str (repeat 500 "x"))
                                                "\">Ad</a>"))))))))

(deftest tracker-message-link-limit-test
  (testing "an address of 500 characters is kept and a longer one is not"
    (let [address #(str "https://shop.example/" (apply str (repeat (- % 21) "x")))
          links #(:links (mail/tracker-message (assoc canonical :html (str "<a href=\"" (address %) "\">Go</a>"))))]
      (is (= [(address 500)] (links 500)))
      (is (nil? (links 501))))))
