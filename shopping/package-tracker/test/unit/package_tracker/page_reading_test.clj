(ns package-tracker.page-reading-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is testing]]
            [package-tracker.logic.tracking :as tracking]))

(def ^:private read-at "2027-01-02T12:00:00Z")

(def ^:private later "2027-01-03T12:00:00Z")

(def ^:private locales [(assoc (edn/read-string (slurp "src/package_tracker/en_us.edn")) :timezone "UTC")])

(def ^:private parcel
  {:merchant "Example Market" :order-id "1001/A" :product-name "Notebook" :status :order-confirmed
   :status-source :official-page :status-confirmed-at read-at :status-sent-at read-at
   :sent-at read-at :estimated-delivery "2027-01-08"})

(def ^:private parcel-id "order:example market:1001/A")

(def ^:private mailed-id "tracking:AB123456789CD")

(defn- mail
  "A shop mail about the parcel with the given ID, moment and sentence."
  [message-id sent-at sentence]
  {:provider "shop" :mailbox "All Mail" :message-id message-id :sent-at sent-at :subject "Your order"
   :from {:name "Bookstore" :email "orders@example.test"}
   :body (str "Tracking number: AB123456789CD. " sentence)})

(def ^:private shipped-mail
  (mail "m-1" "2027-01-01T09:00:00Z" "Your order has shipped. Estimated delivery: January 5, 2027"))

(defn- scan
  "The state after a sweep scanned some mail."
  [state & messages]
  (tracking/record-messages locales state messages later))

(defn- sent
  "The state after the waiting reminder reached the user."
  [state]
  (tracking/acknowledge-pulse state mailed-id {:id "1"} read-at "UTC"))

(def ^:private state
  (sent (scan {} shipped-mail)))

(defn- told
  "A tracked parcel whose current status the user already knows."
  [shipment]
  (let [fingerprint (select-keys shipment [:merchant :product-name :order-id :carrier :tracking-code :status
                                           :estimated-delivery])]
    {:shipment shipment :fingerprint fingerprint :last-notified-fingerprint fingerprint}))

(defn- refusal
  "Why a change was refused and the fields it names, or the state it returned."
  [change]
  (try {:returned (change)}
       (catch clojure.lang.ExceptionInfo refused
         (let [{:keys [reason problems]} (ex-data refused)]
           [reason (mapv first problems)]))))

(defn- read-page
  "The state after a page showed a status, and perhaps a date, at one moment."
  ([state page] (read-page state page read-at))
  ([state page at] (tracking/record-page state mailed-id page at)))

(defn- waiting
  "The text and date of the reminder a state holds for the mailed parcel."
  [state]
  (some-> (get-in state [:pending mailed-id]) (select-keys [:what :when])))

(deftest a-parcel-added-from-its-page-is-tracked-without-a-reminder-test
  (let [added (tracking/add-parcel state parcel)]
    (is (= (assoc-in state [:shipments parcel-id] (told parcel)) added))
    (testing "adding it again changes nothing, whatever the page says by then"
      (is (= added (tracking/add-parcel added (assoc parcel :status :in-transit :estimated-delivery "2027-01-09")))))
    (testing "a second parcel of the order gets its own entry"
      (is (= #{mailed-id parcel-id "order:example market:1001/B"}
             (set (keys (:shipments (tracking/add-parcel added (assoc parcel :order-id "1001/B"))))))))
    (testing "a parcel now stored under another ID is recognised by its former one"
      (let [renamed (assoc-in state [:shipments "tracking:ZZ000000000ZZ"]
                              (assoc (told parcel) :shipment-aliases #{parcel-id}))]
        (is (= renamed (tracking/add-parcel renamed parcel))))))
  (testing "the first parcel ever starts a versioned state"
    (is (= {:version 1 :shipments {parcel-id (told parcel)}} (tracking/add-parcel {} parcel)))))

(deftest removing-a-parcel-takes-only-that-parcel-and-its-reminder-test
  (let [both (-> (tracking/add-parcel state parcel)
                 (assoc :pending {parcel-id {:shipment-id parcel-id} mailed-id {:shipment-id mailed-id}}))]
    (is (= (assoc state :pending {mailed-id {:shipment-id mailed-id}})
           (tracking/remove-parcel both parcel-id)))
    (is (= [:unknown-shipment [:shipment-id]] (refusal #(tracking/remove-parcel both "order:example market:9/Z"))))))

(deftest a-new-status-on-a-page-is-stored-with-its-provenance-and-queued-test
  (let [read (read-page state {:status :in-transit :eta "2027-01-06"})]
    (is (= {:status :in-transit :status-source :official-page :status-confirmed-at read-at :status-sent-at read-at
            :mail-known-until "2027-01-01T09:00:00Z" :sent-at read-at :estimated-delivery "2027-01-06"
            :source {:provider "shop" :message-id "m-1"}}
           (select-keys (get-in read [:shipments mailed-id :shipment])
                        [:status :status-source :status-confirmed-at :status-sent-at :mail-known-until :sent-at
                         :estimated-delivery :source])))
    (is (= {:what "Bookstore: In transit. Tracking: AB123456789CD. Estimated delivery: 2027-01-06." :when "2027-01-06"}
           (waiting read)))))

(defn- news
  "A state without the moment and source of the mailed parcel's last confirmation."
  [state]
  (update-in state [:shipments mailed-id :shipment] dissoc :status-source :status-confirmed-at :mail-known-until))

(deftest a-page-that-shows-nothing-new-is-no-news-test
  (is (= (news state) (news (read-page state {:status :shipped :eta "2027-01-05"}))))
  (testing "a page without a date does not take the mailed one away"
    (is (= (news state) (news (read-page state {:status :shipped})))))
  (testing "a reminder the page confirms keeps waiting, unchanged"
    (let [unsent (scan {} shipped-mail)]
      (is (some? (waiting unsent)))
      (is (= (news unsent) (news (read-page unsent {:status :shipped :eta "2027-01-05"}))))))
  (testing "a new date or product name alone is a change"
    (is (= "2027-01-07" (:when (waiting (read-page state {:status :shipped :eta "2027-01-07"})))))
    (is (= "Bookstore: Atlas. Shipped. Tracking: AB123456789CD. Estimated delivery: 2027-01-05."
           (:what (waiting (read-page state {:status :shipped :product "Atlas"})))))))

(deftest a-page-that-confirms-the-mail-outranks-mail-sent-before-it-test
  (let [confirmed (read-page state {:status :shipped} later)
        delay-mail (fn [message-id sent-at] (mail message-id sent-at "Your order is delayed."))
        stored (fn [state] (get-in state [:shipments mailed-id :shipment]))
        scanned (scan confirmed (delay-mail "m-2" "2027-01-02T09:00:00Z"))]
    (is (= [:shipped nil] [(:status (stored scanned)) (waiting scanned)]))
    (testing "also when an earlier page had confirmed it before"
      (let [twice (read-page (read-page state {:status :shipped}) {:status :shipped} later)]
        (is (nil? (waiting (scan twice (delay-mail "m-2" "2027-01-03T09:00:00Z")))))))
    (testing "without that page, or sent after it, the same mail is news"
      (is (some? (waiting (scan state (delay-mail "m-2" "2027-01-02T09:00:00Z")))))
      (is (some? (waiting (scan confirmed (delay-mail "m-3" "2027-01-04T09:00:00Z"))))))
    (testing "a delivery mailed before the page but scanned after it still counts, and is told"
      (let [delivery (mail "m-4" "2027-01-02T13:00:00Z" "Your order was delivered.")
            delivered (scan confirmed delivery)]
        (is (= [:delivered "2027-01-02T13:00:00Z"] ((juxt :status :sent-at) (stored delivered))))
        (is (= {:what "Bookstore: Delivered. Tracking: AB123456789CD."}
               (waiting delivered) (waiting (scan delivered shipped-mail delivery))))))
    (testing "a confirmation does not make old mail recent, so the parcel still ages out"
      (is (= "2027-01-01T09:00:00Z" (:sent-at (stored confirmed)))))))

(deftest a-page-without-a-date-never-alerts-a-second-time-test
  (let [heard (sent (read-page state {:status :out-for-delivery :eta "2027-01-02"}))
        mailed (fn [sentence] (scan heard (mail "m-5" "2027-01-03T09:00:00Z" sentence)))
        mailed-out (mailed "Your order is out for delivery. Estimated delivery: January 4, 2027")
        out {:status :out-for-delivery}]
    (is (= "2027-01-04" (get-in mailed-out [:shipments mailed-id :shipment :estimated-delivery])))
    (doseq [[why undated] {"only mail named the new day" (read-page mailed-out out later)
                           "the page adds a name" (read-page mailed-out (assoc out :product "Atlas") later)
                           "the page changes the status back"
                           (read-page (sent (mailed "Your order is delayed. Estimated delivery: January 4, 2027")) out later)}]
      (is (= [nil nil] [(waiting undated) (waiting (scan undated shipped-mail))]) why)
      (is (some? (waiting (read-page undated (assoc out :eta "2027-01-04") later))) (str why ", then a page does")))
    (testing "nor does it take back an unsent alert for a day a page named"
      (let [moved (read-page heard (assoc out :eta "2027-01-03"))
            mailed-back (scan moved (mail "m-7" "2027-01-03T09:00:00Z"
                                          "Your order is out for delivery. Estimated delivery: January 2, 2027"))]
        (is (some? (waiting moved)))
        (doseq [before [moved mailed-back]
                page [out (assoc out :product "Atlas")]]
          (is (= "2027-01-03" (:when (waiting (read-page before page later))))))))
    (testing "but its confirmation is kept, so older mail cannot replace the status"
      (is (nil? (waiting (scan (read-page mailed-out out "2027-01-03T11:00:00Z")
                               (mail "m-6" "2027-01-03T10:00:00Z" "Your order is delayed."))))))))

(deftest a-page-without-a-date-respects-an-alert-of-an-earlier-version-test
  (let [heard (-> (sent (read-page state {:status :out-for-delivery :eta "2027-01-02"}))
                  (update-in [:shipments mailed-id] dissoc :out-for-delivery-alerted-at :out-for-delivery-alerted-for)
                  (scan (mail "m-5" "2027-01-03T09:00:00Z"
                              "Your order is out for delivery. Estimated delivery: January 4, 2027"))
                  (update-in [:shipments mailed-id] dissoc :out-for-delivery-alerted-at))
        undated (read-page heard {:status :out-for-delivery} later)]
    (is (= [nil nil] [(waiting undated) (waiting (scan undated shipped-mail))]))))

(deftest a-page-that-takes-a-day-back-drops-its-unsent-alert-test
  (let [heard (sent (read-page state {:status :out-for-delivery :eta "2027-01-02"}))
        moved (read-page heard {:status :out-for-delivery :eta "2027-01-03"})
        taken-back (read-page moved {:status :out-for-delivery :eta "2027-01-02"} later)]
    (is (some? (waiting moved)))
    (is (nil? (waiting taken-back)))
    (is (= (waiting moved) (waiting (read-page taken-back {:status :out-for-delivery :eta "2027-01-03"} later))))))

(deftest a-product-name-alone-does-not-withdraw-a-date-test
  (let [delayed (scan state (mail "m-2" "2027-01-02T09:00:00Z"
                                  "Your order is delayed. Estimated delivery: January 8, 2027"))
        named (read-page delayed {:status :delayed :product "Atlas"})]
    (is (= "2027-01-08" (:when (waiting delayed)) (:when (waiting named))))
    (is (re-find #"Atlas" (:what (waiting named))))))

(deftest a-finished-parcel-keeps-no-delivery-date-test
  (let [added (tracking/add-parcel state (assoc parcel :status-source :official-marketplace))
        stored (fn [state id] ((juxt :status :estimated-delivery) (get-in state [:shipments id :shipment])))]
    (doseq [status [:delivered :return-to-sender :damaged-return]]
      (is (= [status nil]
             (stored (tracking/record-page added parcel-id {:status status :eta "2027-01-08"} later) parcel-id)))
      (testing "also when mail had already finished it with a date"
        (let [mailed (assoc-in state [:shipments mailed-id] (told {:tracking-code "AB123456789CD" :status status
                                                                   :sent-at read-at :estimated-delivery "2027-01-08"}))
              confirmed (read-page mailed {:status status} later)]
          (is (= [[status nil] nil] [(stored confirmed mailed-id) (waiting confirmed)])))))))

(deftest news-from-a-page-is-not-repeated-by-mail-that-says-the-same-test
  (let [heard (sent (read-page state {:status :in-transit}))]
    (is (nil? (waiting heard)))
    (testing "neither by newer mail nor by reading the old mail again"
      (is (nil? (waiting (scan heard (mail "m-2" "2027-01-03T09:00:00Z" "Your order is in transit.")))))
      (is (nil? (waiting (scan heard shipped-mail)))))
    (testing "while a page that falls back to an earlier status is news again"
      (is (re-find #"Shipped" (:what (waiting (read-page heard {:status :shipped} later))))))))

(deftest a-page-corrects-a-waiting-reminder-or-drops-it-when-already-heard-test
  (let [misread (-> state
                    (assoc-in [:shipments mailed-id :shipment :status] :delayed)
                    (assoc-in [:pending mailed-id] {:shipment-id mailed-id :created-at "2027-01-01T10:00:00Z"
                                                    :fingerprint {:status :delayed}}))
        corrected (read-page misread {:status :in-transit})]
    (is (= {} (:pending (read-page misread {:status :shipped}))))
    (is (re-find #"In transit" (:what (waiting corrected))))
    (is (= "2027-01-01T10:00:00Z" (get-in corrected [:pending mailed-id :created-at])))))

(deftest a-delay-without-a-date-withdraws-the-old-date-for-good-test
  (doseq [status [:delayed :exception :delivery-attempt :recipient-unavailable]
          :let [read (read-page state {:status status})
                date (fn [state] (get-in state [:shipments mailed-id :shipment :estimated-delivery]))]]
    (is (some? (waiting read)) status)
    (is (not (contains? (waiting read) :when)) status)
    (is (not (re-find #"Estimated" (:what (waiting read)))) status)
    (testing "reading the old mail again does not bring it back, also after newer mail without a date"
      (is (nil? (date (scan (sent read) shipped-mail))))
      (is (nil? (date (-> (sent read)
                          (scan (mail "m-2" "2027-01-03T09:00:00Z" "Your order is in transit."))
                          (scan shipped-mail))))))
    (testing "a date in newer mail counts, and stays"
      (is (= "2027-01-09"
             (date (-> (sent read)
                       (scan (mail "m-3" "2027-01-03T09:00:00Z"
                                   "Your order is in transit. Estimated delivery: January 9, 2027"))
                       (scan shipped-mail)))))))
  (testing "a date on a later page counts, and old mail does not remove it"
    (let [dated (-> (read-page state {:status :delayed}) (read-page {:status :delayed :eta "2027-01-12"} later))]
      (is (= "2027-01-12" (:when (waiting dated)) (:when (waiting (scan dated shipped-mail)))))))
  (testing "a delay with a date keeps that date, and other statuses keep the mailed one"
    (is (= "2027-01-09" (:when (waiting (read-page state {:status :delayed :eta "2027-01-09"})))))
    (is (= "2027-01-05" (:when (waiting (read-page state {:status :in-transit})))))))

(deftest a-delivery-read-on-a-page-is-told-once-and-mail-cannot-reopen-it-test
  (let [delivered (read-page state {:status :delivered :eta "2027-01-05"})
        scanned (scan (sent delivered) shipped-mail (mail "m-2" "2027-01-03T09:00:00Z" "Your order has shipped."))]
    (is (= {:what "Bookstore: Delivered. Tracking: AB123456789CD."} (waiting delivered)))
    (is (= [:delivered :official-page nil read-at]
           ((juxt :status :status-source :estimated-delivery :status-confirmed-at)
            (get-in scanned [:shipments mailed-id :shipment]))))
    (is (nil? (waiting scanned)))
    (testing "but a later page can correct a delivery that was read wrongly"
      (is (= {:what "Bookstore: In transit. Tracking: AB123456789CD."}
             (waiting (read-page (sent delivered) {:status :in-transit} later)))))))

(deftest a-return-read-on-a-page-has-no-delivery-date-test
  (is (= {:what "Bookstore: Returning to sender. Tracking: AB123456789CD."}
         (waiting (read-page state {:status :return-to-sender})))))

(deftest a-page-out-for-delivery-alerts-once-per-day-it-names-test
  (let [alerts (fn [state] (mapv :what (tracking/out-for-delivery-alerts state read-at)))
        out (fn [state date] (read-page state {:status :out-for-delivery :eta date}))
        second-round "Bookstore: Out for delivery. Tracking: AB123456789CD. Estimated delivery: 2027-01-03."
        moved-mail (mail "m-5" "2027-01-02T10:00:00Z"
                         "Your order is out for delivery. Estimated delivery: January 3, 2027")
        heard (sent (out state "2027-01-02"))]
    (is (= ["Bookstore: Out for delivery. Tracking: AB123456789CD. Estimated delivery: 2027-01-02."]
           (alerts (out state "2027-01-02"))))
    (is (= (news heard) (news (read-page heard {:status :out-for-delivery :eta "2027-01-02"} later))))
    (testing "a second round alerts again only with a new date, also when the failed attempt already named it"
      (let [missed (fn [date] (sent (read-page heard {:status :delivery-attempt :eta date})))]
        (is (= [] (alerts (out (missed "2027-01-02") "2027-01-02"))))
        (is (= [second-round] (alerts (out heard "2027-01-03")) (alerts (out (missed "2027-01-03") "2027-01-03"))))))
    (testing "mail with a new date stays silent, but neither hides nor delays the page's alert"
      (is (= [] (alerts (scan heard moved-mail))))
      (is (= [second-round] (alerts (scan (out heard "2027-01-03") moved-mail))))
      (is (= [second-round] (alerts (out (scan heard moved-mail) "2027-01-03")))))
    (testing "an alert without a date counts for the day it was sent"
      (let [undated (-> (update-in state [:shipments mailed-id :shipment] dissoc :estimated-delivery)
                        (read-page {:status :out-for-delivery})
                        sent)]
        (is (= [] (alerts (out undated "2027-01-02"))))
        (is (= [second-round] (alerts (out undated "2027-01-03"))))))
    (testing "an alert sent by an earlier version counts for the date it named"
      (let [earlier (update-in heard [:shipments mailed-id] dissoc :out-for-delivery-alerted-for)]
        (is (= [] (alerts (out earlier "2027-01-02"))))
        (is (= [second-round] (alerts (out earlier "2027-01-03"))))))))

(deftest an-unsent-alert-keeps-the-day-its-page-named-test
  (let [heard (sent (read-page state {:status :out-for-delivery :eta "2027-01-02"}))
        alerts (fn [state] (mapv :what (tracking/out-for-delivery-alerts state read-at)))
        other-day (mail "m-5" "2027-01-03T09:00:00Z"
                        "Your order is out for delivery. Estimated delivery: January 4, 2027")
        unsent (scan (read-page heard {:status :out-for-delivery :eta "2027-01-03"}) other-day)]
    (is (= ["Bookstore: Out for delivery. Tracking: AB123456789CD. Estimated delivery: 2027-01-03."]
           (alerts unsent) (alerts (scan unsent shipped-mail))))
    (testing "another waiting reminder is not an alert, and gives way to the parcel's newer status"
      (is (nil? (waiting (scan (read-page heard {:status :delivery-attempt :eta "2027-01-03"})
                               (mail "m-6" "2027-01-03T09:00:00Z" "Your order is out for delivery."))))))))

(deftest an-alert-sent-early-counts-for-the-day-it-named-test
  (let [early (sent (read-page state {:status :out-for-delivery :eta "2027-01-03"}))
        alerts (fn [date]
                 (count (tracking/out-for-delivery-alerts (read-page early {:status :out-for-delivery :eta date}) read-at)))]
    (is (= [0 1] [(alerts "2027-01-03") (alerts "2027-01-02")]))))

(deftest an-undated-alert-counts-for-the-users-own-day-test
  (let [undated (-> (update-in state [:shipments mailed-id :shipment] dissoc :estimated-delivery)
                    (read-page {:status :out-for-delivery}))
        alerted-for (fn [timezone]
                      (get-in (tracking/acknowledge-pulse undated mailed-id {:id "1"} "2027-01-03T01:30:00Z" timezone)
                              [:shipments mailed-id :out-for-delivery-alerted-for]))]
    (is (= ["2027-01-02" "2027-01-03"] (mapv alerted-for ["America/Sao_Paulo" "UTC"])))))

(deftest an-undated-alert-of-an-earlier-version-counts-for-the-day-it-was-sent-test
  (let [earlier (-> (update-in state [:shipments mailed-id :shipment] dissoc :estimated-delivery)
                    (read-page {:status :out-for-delivery})
                    sent
                    (update-in [:shipments mailed-id] dissoc :out-for-delivery-alerted-for))
        alerts (fn [state date]
                 (count (tracking/out-for-delivery-alerts (read-page state {:status :out-for-delivery :eta date}) read-at)))]
    (is (= [0 1] [(alerts earlier "2027-01-02") (alerts earlier "2027-01-03")]))
    (testing "an alert whose moment is unknown counts for every day"
      (is (= 0 (alerts (assoc-in earlier [:shipments mailed-id :out-for-delivery-alerted-at] :before-alerts)
                       "2027-01-03"))))))

(deftest a-page-confirms-a-mailed-delivery-without-telling-it-again-test
  (let [mailed-delivery (sent (scan state (mail "m-6" "2027-01-02T09:00:00Z" "Your order was delivered.")))
        confirmed (read-page mailed-delivery {:status :delivered})]
    (is (= :delivered (get-in mailed-delivery [:shipments mailed-id :shipment :status])))
    (is (nil? (waiting confirmed)))
    (is (= [:delivered nil]
           (let [reopened (scan confirmed (mail "m-7" "2027-01-03T09:00:00Z" "Your order is in transit."))]
             [(get-in reopened [:shipments mailed-id :shipment :status]) (waiting reopened)])))))

(deftest mail-newer-than-a-page-is-news-test
  (let [heard (sent (read-page state {:status :in-transit}))
        newer (scan heard (mail "m-8" "2027-01-03T09:00:00Z" "Your order is delayed."))]
    (is (re-find #"Delivery delayed" (:what (waiting newer))))
    (is (nil? (get-in newer [:shipments mailed-id :shipment :status-source])))))

(deftest an-old-code-cannot-acknowledge-the-same-news-when-it-returns-test
  (let [first-time (read-page state {:status :in-transit})
        between (-> (sent first-time) (read-page {:status :delayed}) sent)
        returned (read-page between {:status :in-transit :eta "2027-01-05"} later)]
    (is (= (waiting first-time) (waiting returned)))
    (is (= [:news-changed [:news-id]]
           (refusal #(tracking/holding-news returned mailed-id (:news-id (tracking/reminder first-time mailed-id))))))))

(deftest a-named-parcel-is-unchanged-by-a-page-without-a-name-test
  (let [named (sent (read-page state {:status :shipped :product "Atlas"}))]
    (is (= (news named) (news (read-page named {:status :shipped} later))))
    (is (= (news named) (news (read-page named {:status :shipped :product "Atlas"} later))))))

(deftest a-page-revives-an-unsent-alert-whose-mail-grew-old-test
  (let [mailed-out (scan {} (mail "m-9" "2027-01-01T09:00:00Z" "Your order is out for delivery."))
        now "2027-01-03T12:00:00Z"]
    (is (= [] (tracking/out-for-delivery-alerts mailed-out now)))
    (is (= [mailed-id] (mapv :shipment-id (tracking/out-for-delivery-alerts
                                           (read-page mailed-out {:status :out-for-delivery} now) now))))))

(deftest joined-records-keep-what-only-one-of-them-knows-test
  (let [order-id "order:bookstore:B-1001"
        order {:merchant "Bookstore" :order-id "B-1001" :status :out-for-delivery :sent-at "2027-01-01T08:00:00Z"
               :source {:provider "shop" :message-id "m-0"}}
        both (-> state
                 (assoc-in [:shipments order-id] (assoc (told order) :out-for-delivery-alerted-at read-at))
                 (assoc-in [:shipments mailed-id :out-for-delivery-alerted-at] nil))
        joined (scan both (mail "m-2" "2027-01-02T09:00:00Z" "Order Number: B-1001. Your order has shipped."))]
    (is (= [mailed-id] (keys (:shipments joined))))
    (is (= read-at (get-in joined [:shipments mailed-id :out-for-delivery-alerted-at])))))

(deftest a-page-cannot-overrule-the-user-or-name-an-unknown-shipment-test
  (is (= [:user-confirmed [:shipment-id]]
         (refusal #(read-page (tracking/confirm-delivery state mailed-id read-at) {:status :delayed}))))
  (is (= [:unknown-shipment [:shipment-id]]
         (refusal #(tracking/record-page state "tracking:XX" {:status :delayed} read-at)))))

(deftest a-reminder-is-acknowledged-only-by-the-news-it-still-holds-test
  (let [first-news (read-page state {:status :in-transit :eta "2027-01-06"})
        news-id (:news-id (tracking/reminder first-news mailed-id))
        changed (read-page first-news {:status :delayed :eta "2027-01-09"} later)]
    (is (re-matches #"[0-9a-f]{8}" news-id))
    (is (= (waiting first-news) (select-keys (tracking/reminder first-news mailed-id) [:what :when])))
    (is (nil? (tracking/reminder state mailed-id)))
    (is (= first-news (tracking/holding-news first-news mailed-id news-id)))
    (testing "a key without a value does not make other news"
      (is (= news-id (:news-id (tracking/reminder (update-in first-news [:pending mailed-id :fingerprint]
                                                             (fn [fingerprint] (into {} (filter val) fingerprint)))
                                                  mailed-id)))))
    (is (= [:news-changed [:news-id]] (refusal #(tracking/holding-news changed mailed-id news-id))))
    (is (= [:news-changed [:news-id]] (refusal #(tracking/holding-news first-news mailed-id nil))))
    (is (= [:nothing-pending [:shipment-id]] (refusal #(tracking/holding-news state mailed-id news-id))))
    (is (= [:unknown-shipment [:shipment-id]] (refusal #(tracking/holding-news state "tracking:XX" news-id))))))

(deftest what-the-user-already-heard-leaves-no-reminder-test
  (let [read (read-page state {:status :in-transit :eta "2027-01-06"})
        heard (tracking/already-heard read mailed-id)]
    (is (= {} (:pending heard)))
    (is (nil? (waiting (read-page heard {:status :in-transit :eta "2027-01-06"} later))))
    (is (some? (waiting (read-page heard {:status :shipped :eta "2027-01-06"} later))))
    (is (= state (tracking/already-heard state mailed-id)))))

(deftest a-refusal-never-repeats-the-shipment-id-test
  (let [refused (try (tracking/remove-parcel state "tracking:PRIVATE1")
                     (catch clojure.lang.ExceptionInfo refused refused))]
    (is (= :unknown-shipment (:reason (ex-data refused))))
    (is (not (re-find #"PRIVATE1" (str (ex-message refused) (ex-data refused)))))))
