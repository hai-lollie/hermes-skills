(ns package-tracker.order-page-test
  (:require [clojure.test :refer [deftest is testing]]
            [package-tracker.logic.order-page :as order-page]
            [package-tracker.logic.tracking :as tracking]))

(def ^:private read-at "2027-01-02T12:00:00Z")

(def ^:private shops ["Other Shop" "Example Market"])

(def ^:private page-order
  {:merchant "Example Market" :order "1001" :parcel "A" :product "Notebook" :status :order-confirmed
   :eta "2027-01-08" :page "https://market.example/orders/1001?parcel=A"})

(defn- problems
  "The fields a refused order names, or the parcel it became."
  [order]
  (try {:accepted (order-page/order-parcel shops order read-at)}
       (catch clojure.lang.ExceptionInfo refused (mapv first (:problems (ex-data refused))))))

(deftest an-order-page-becomes-one-parcel-with-its-own-key-test
  (let [parcel (order-page/order-parcel shops page-order read-at)]
    (is (= {:merchant "Example Market" :order-id "1001/A" :product-name "Notebook" :status :order-confirmed
            :status-source :official-marketplace :status-confirmed-at read-at :status-sent-at read-at
            :sent-at read-at :estimated-delivery "2027-01-08"}
           parcel))
    (is (= "order:example market:1001/A" (tracking/shipment-identity parcel))))
  (testing "a page without a date gives no estimate"
    (is (not (contains? (order-page/order-parcel shops (dissoc page-order :eta) read-at) :estimated-delivery)))
    (is (not (contains? (order-page/order-parcel shops (assoc page-order :eta nil) read-at) :estimated-delivery))))
  (testing "the shop keeps the spelling of the list, so one shop never gets two keys"
    (is (= "Example Market" (:merchant (order-page/order-parcel shops (assoc page-order :merchant " example MARKET ") read-at))))))

(deftest an-order-with-an-unusable-part-is-refused-by-field-test
  (doseq [[field values] {:merchant [nil "" "Mail Shop" 7]
                          :order [nil "" " " "10/01" "10 01" 1001 (apply str (repeat 81 "1"))]
                          :parcel [nil "" " " "A/B" "A B" 7]
                          :product [nil "" "  " 7 (apply str (repeat 61 "x")) "two\nlines"]
                          :status [nil "shipped" :delivered :out-for-delivery :return-to-sender :unknown]
                          :eta ["" "soon" "08/01/2027" "2027-02-30" 20270108]
                          :page [nil "" "market.example/orders" "http://market.example/orders" "https:///orders"
                                 "https://market.example/two words" 7]
                          :note [7 "" (apply str (repeat 501 "x"))]}
          value values]
    (is (= [field] (problems (assoc page-order field value))) (pr-str field value))))

(deftest every-problem-of-an-order-is-named-at-once-without-its-value-test
  (let [refused (try (order-page/order-parcel shops (assoc page-order :parcel nil :page "secret-page") read-at)
                     (catch clojure.lang.ExceptionInfo refused refused))]
    (is (= [:parcel :page] (mapv first (:problems (ex-data refused)))))
    (is (re-find #"^Nothing was changed\. :parcel .+; :page " (ex-message refused)))
    (is (not (re-find #"secret-page" (str (ex-message refused) (ex-data refused)))))))

(deftest the-longest-allowed-parts-are-accepted-test
  (is (= {:order-id (str (apply str (repeat 80 "1")) "/A") :product-name (apply str (repeat 60 "x"))}
         (select-keys (order-page/order-parcel shops (assoc page-order
                                                            :order (apply str (repeat 80 "1"))
                                                            :product (apply str (repeat 60 "x"))
                                                            :note (apply str (repeat 500 "x")))
                                               read-at)
                      [:order-id :product-name]))))

(deftest every-status-before-delivery-day-can-be-added-test
  (doseq [status [:order-confirmed :label-created :shipped :in-transit :delayed]]
    (is (= status (:status (order-page/order-parcel shops (assoc page-order :status status) read-at))))))

(deftest a-parcel-out-for-delivery-is-pointed-at-its-page-check-test
  (let [refused (try (order-page/order-parcel shops (assoc page-order :status :out-for-delivery) read-at)
                     (catch clojure.lang.ExceptionInfo refused refused))]
    (is (re-find #"as :in-transit, then run :record-lookup" (ex-message refused)))))

(deftest a-shop-is-listed-whatever-its-case-or-outer-spaces-test
  (is (= "Example Market" (order-page/listed-shop shops " EXAMPLE market")))
  (is (nil? (order-page/listed-shop shops "Example")))
  (is (nil? (order-page/listed-shop [] "Example Market")))
  (is (nil? (order-page/listed-shop shops nil))))
