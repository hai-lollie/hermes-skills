(ns package-tracker.page-reading-test
  (:require [clojure.test :refer [deftest is testing]]
            [package-tracker.logic.tracking :as tracking]))

(def ^:private read-at "2027-01-02T12:00:00Z")

(def ^:private parcel
  {:merchant "Example Market" :order-id "1001/A" :product-name "Notebook" :status :order-confirmed
   :status-source :official-marketplace :status-confirmed-at read-at :status-sent-at read-at
   :sent-at read-at :estimated-delivery "2027-01-08"})

(def ^:private parcel-id "order:example market:1001/A")

(def ^:private mailed-id "tracking:AB123456789CD")

(def ^:private mailed
  {:merchant "Bookstore" :order-id "B-1001" :tracking-code "AB123456789CD" :product-name "Novel" :status :shipped
   :sent-at "2027-01-01T09:00:00Z" :status-sent-at "2027-01-01T09:00:00Z" :estimated-delivery "2027-01-05"})

(defn- told
  "A tracked parcel whose current status the user already knows."
  [shipment]
  (let [fingerprint (select-keys shipment [:merchant :product-name :order-id :carrier :tracking-code :status
                                           :estimated-delivery])]
    {:shipment shipment :fingerprint fingerprint :last-notified-fingerprint fingerprint}))

(def ^:private state
  {:version 1 :shipments {mailed-id (told mailed)} :pending {}})

(defn- refusal
  "What a refused change says, or the state it returned."
  [change]
  (try {:returned (change)}
       (catch clojure.lang.ExceptionInfo refused (select-keys (ex-data refused) [:reason :shipment-id]))))

(deftest a-parcel-added-from-its-page-is-tracked-without-a-reminder-test
  (let [added (tracking/add-parcel state parcel)]
    (is (= (assoc-in state [:shipments parcel-id] (told parcel)) added))
    (testing "adding it again changes nothing, whatever the page says by then"
      (is (= added (tracking/add-parcel added (assoc parcel :status :in-transit :estimated-delivery "2027-01-09")))))
    (testing "a second parcel of the order gets its own entry"
      (is (= #{mailed-id parcel-id "order:example market:1001/B"}
             (set (keys (:shipments (tracking/add-parcel added (assoc parcel :order-id "1001/B"))))))))
    (testing "a parcel now stored under another ID is recognised by its former one"
      (let [renamed (-> state
                        (assoc-in [:shipments "tracking:ZZ000000000ZZ"]
                                  (assoc (told parcel) :shipment-aliases #{parcel-id})))]
        (is (= renamed (tracking/add-parcel renamed parcel))))))
  (testing "the first parcel ever starts a versioned state"
    (is (= {:version 1 :shipments {parcel-id (told parcel)}} (tracking/add-parcel {} parcel)))))

(deftest removing-a-parcel-takes-only-that-parcel-and-its-reminder-test
  (let [waiting (-> (tracking/add-parcel state parcel)
                    (assoc :pending {parcel-id {:shipment-id parcel-id} mailed-id {:shipment-id mailed-id}}))]
    (is (= (assoc state :pending {mailed-id {:shipment-id mailed-id}})
           (tracking/remove-parcel waiting parcel-id)))
    (is (= {:shipment-id "order:example market:9/Z" :reason :unknown-shipment}
           (refusal #(tracking/remove-parcel waiting "order:example market:9/Z"))))))

(deftest a-corrected-status-replaces-the-mailed-one-and-waits-to-be-told-test
  (let [page {:status :in-transit :source :official-carrier :eta "2027-01-06"}
        corrected (tracking/correct-status state mailed-id page read-at)]
    (is (= (assoc mailed
                  :status :in-transit :status-source :official-carrier :status-confirmed-at read-at
                  :status-sent-at read-at :mail-known-until "2027-01-01T09:00:00Z" :sent-at read-at
                  :estimated-delivery "2027-01-06")
           (get-in corrected [:shipments mailed-id :shipment])))
    (is (= {:what "Bookstore order B-1001: Novel. In transit. Tracking: AB123456789CD. Estimated delivery: 2027-01-06."
            :when "2027-01-06" :created-at read-at}
           (select-keys (get-in corrected [:pending mailed-id]) [:what :when :created-at])))
    (testing "a product name read on the page replaces the mailed one"
      (is (= "Atlas" (get-in (tracking/correct-status state mailed-id (assoc page :product "Atlas") read-at)
                             [:shipments mailed-id :shipment :product-name]))))
    (testing "a waiting reminder keeps its age, and goes away when the user already knows the page's status"
      (let [waiting (assoc-in state [:pending mailed-id] {:shipment-id mailed-id :created-at "2027-01-01T10:00:00Z"
                                                          :fingerprint {:status :delayed}})]
        (is (= "2027-01-01T10:00:00Z"
               (get-in (tracking/correct-status waiting mailed-id page read-at) [:pending mailed-id :created-at])))
        (is (= {} (:pending (tracking/correct-status waiting mailed-id
                                                     {:status :shipped :source :official-carrier :eta "2027-01-05"}
                                                     read-at))))))))

(deftest a-return-read-on-a-page-finishes-the-parcel-without-a-date-test
  (let [returned (tracking/correct-status state mailed-id {:status :return-to-sender :source :official-marketplace} read-at)]
    (is (= [:return-to-sender :official-marketplace]
           ((juxt :status :status-source) (get-in returned [:shipments mailed-id :shipment]))))
    (is (not (contains? (get-in returned [:pending mailed-id]) :when)))))

(deftest a-correction-that-has-its-own-command-or-would-be-undone-is-refused-test
  (doseq [[page reason] {{:status :delivered :source :official-carrier} :use-confirm-delivery
                         {:status :out-for-delivery :source :official-carrier} :use-confirm-out-for-delivery
                         {:status :lost :source :official-carrier} :unknown-status
                         {:status nil :source :official-carrier} :unknown-status
                         {:status :in-transit :source :user-confirmed} :unknown-source
                         {:status :in-transit} :unknown-source
                         {:status :in-transit :source :official-carrier} :eta-cleared}]
    (is (= {:reason reason :shipment-id mailed-id}
           (refusal #(tracking/correct-status state mailed-id page read-at)))
        (pr-str page)))
  (testing "a parcel that never had a date needs none"
    (is (= :in-transit
           (-> (tracking/correct-status (update-in state [:shipments mailed-id :shipment] dissoc :estimated-delivery)
                                        mailed-id {:status :in-transit :source :official-carrier} read-at)
               (get-in [:shipments mailed-id :shipment :status])))))
  (testing "what the user confirmed stays"
    (is (= {:reason :user-confirmed :shipment-id mailed-id}
           (refusal #(tracking/correct-status (tracking/confirm-delivery state mailed-id read-at) mailed-id
                                              {:status :delayed :source :official-carrier} read-at)))))
  (testing "an unknown shipment is named"
    (is (= {:reason :unknown-shipment :shipment-id "tracking:XX"}
           (refusal #(tracking/correct-status state "tracking:XX" {:status :delayed :source :official-carrier} read-at))))))

(deftest a-correction-with-an-unusable-date-or-name-is-refused-by-field-test
  (doseq [[field value] [[:eta "soon"] [:eta "2027-02-30"] [:product ""] [:product (apply str (repeat 81 "x"))]]]
    (is (= [field]
           (try (tracking/correct-status state mailed-id
                                         (assoc {:status :in-transit :source :official-carrier :eta "2027-01-06"} field value)
                                         read-at)
                (catch clojure.lang.ExceptionInfo refused (mapv first (:problems (ex-data refused))))))
        (pr-str field value))))
