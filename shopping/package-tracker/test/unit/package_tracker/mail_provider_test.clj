(ns package-tracker.mail-provider-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [package-tracker.plugin.mail-provider :as mail-provider]))

(deftest injected-providers-return-normalized-read-only-mail-test
  (let [calls (atom [])
        providers [{:id :first
                    :mailbox "All Mail"
                    :search! (fn [query]
                               (swap! calls conj [:search :first query])
                               [{:id "10" :messageId "rfc-10" :subject "Shipped" :date "2026-12-12T10:00:00Z"
                                 :from [{:name "Shop" :email "shop@example.test"}]}])
                    :read! (fn [envelope]
                             (swap! calls conj [:read :first (:id envelope)])
                             (assoc envelope :text "Tracking number: AB123456789CD"))}
                   {:id :second
                    :mailbox "Purchases"
                    :search! (fn [query]
                               (swap! calls conj [:search :second query])
                               [{:id "20" :subject "Seu pedido foi enviado" :date "2026-12-12T11:00:00Z"}])
                    :read! (fn [envelope]
                             (swap! calls conj [:read :second (:id envelope)])
                             (assoc envelope :text "Código de rastreio: BR123456789AA"))}]
        collected (mail-provider/collect-mail! providers {:query ["date:45d" "tracking"]})]
    (is (= [[:search :first {:query ["date:45d" "tracking"]}]
            [:read :first "10"]
            [:search :second {:query ["date:45d" "tracking"]}]
            [:read :second "20"]]
           @calls))
    (is (match? {:errors []
                 :messages [{:provider :first
                             :mailbox "All Mail"
                             :message-id "rfc-10"
                             :sent-at "2026-12-12T10:00:00Z"
                             :from {:name "Shop" :email "shop@example.test"}
                             :body "Tracking number: AB123456789CD"}
                            {:provider :second
                             :mailbox "Purchases"
                             :message-id "20"
                             :body "Código de rastreio: BR123456789AA"}]}
                collected))))

(deftest provider-failure-does-not-hide-other-providers-test
  (let [providers [{:id :broken
                    :search! (fn [_] (throw (ex-info "Mail unavailable" {:provider :broken})))
                    :read! identity}
                   {:id :working
                    :mailbox "All Mail"
                    :search! (fn [_] [{:id "30" :subject "Out for delivery"}])
                    :read! (fn [envelope] (assoc envelope :text "Out for delivery"))}]
        collected (mail-provider/collect-mail! providers {})]
    (is (= 1 (count (:messages collected))))
    (is (= :working (get-in collected [:messages 0 :provider])))
    (is (match? {:errors [{:provider :broken :error "Mail unavailable"}]}
                collected))))
