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

(deftest search-terms-test
  (testing "the lookback and every query term become one himalaya search, phrases quoted"
    (is (= ["date:45d" "(tracking or rastreio or \"shipping confirmation\" or \"previsão de entrega\")"]
           (mail/search-terms 45 ["tracking" "rastreio" "shipping confirmation" "previsão de entrega"]))))
  (testing "without query terms only the lookback is searched"
    (is (= ["date:7d"] (mail/search-terms 7 [])))))

(deftest sweep-outcome-test
  (testing "failed searches and unreadable mail are errors; caps are coverage notes"
    (is (= {:errors [{:provider :gmail :gap :search-failed :error "Mail command timed out"}
                     {:provider :proton :gap :message-unreadable :envelope-id "9" :error "Invalid mail message payload"}]
            :coverage [{:provider :proton :gap :envelope-cap-reached}]}
           (mail/sweep-outcome [{:provider :gmail :gap :search-failed :error "Mail command timed out"}
                                {:provider :proton :gap :envelope-cap-reached}
                                {:provider :proton :gap :message-unreadable :envelope-id "9"
                                 :error "Invalid mail message payload"}])))))
