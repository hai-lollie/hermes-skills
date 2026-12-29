(ns package-tracker.lookup-test
  (:require [clojure.test :refer [deftest is testing]]
            [package-tracker.logic.lookup :as lookup]
            [package-tracker.logic.tracking :as tracking]))

(def ^:private now "2027-03-01T12:00:00Z")

(def ^:private settings {:lookback-days 45 :no-mail-merchants ["Example Market"] :timezone "America/Sao_Paulo"})

(def ^:private shipment-id "tracking:AB123456789CD")

(defn- tracked
  "A stored shipment whose current status and date the user already knows."
  [shipment]
  {:shipment shipment
   :last-notified-fingerprint (select-keys shipment [:merchant :order-id :tracking-code :product-name :status
                                                     :estimated-delivery])})

(def ^:private shipped
  {:merchant "Bookstore" :order-id "B-1001" :tracking-code "AB123456789CD" :product-name "Novel" :status :shipped
   :sent-at "2027-02-20T09:00:00Z" :estimated-delivery "2027-03-05"})

(def ^:private state {:shipments {shipment-id (tracked shipped)} :pending {}})

(def ^:private page "https://carrier.example/track?code=AB123456789CD")

(def ^:private found {:result :found :status :in-transit :eta "2027-03-04" :event-at "01/03 09:14" :page page
                      :carrier "Example Express"})

(def ^:private in-transit-text
  "Bookstore order B-1001: Novel. In transit. Tracking: AB123456789CD. Estimated delivery: 2027-03-04.")

(defn- open-ids
  "The IDs of the shipments a sweep must check."
  [state]
  (mapv :shipment-id (lookup/open-shipments state {} settings now)))

(deftest open-shipments-are-the-recent-the-waiting-and-those-without-mail-test
  (doseq [[why shipment open?] [["recent mail" shipped true]
                                ["the last moment of the window" (assoc shipped :sent-at "2027-01-15T12:00:00Z") true]
                                ["older mail" (assoc shipped :sent-at "2027-01-15T11:59:59Z" :estimated-delivery nil) false]
                                ["older mail, still expected" (assoc shipped :sent-at "2026-10-01T00:00:00Z"
                                                                     :estimated-delivery "2027-05-10") true]
                                ["older mail, expected on the window's first day" (assoc shipped :sent-at "2026-10-01T00:00:00Z"
                                                                                         :estimated-delivery "2027-01-15") true]
                                ["older mail, expected before the window" (assoc shipped :sent-at "2026-10-01T00:00:00Z"
                                                                                 :estimated-delivery "2027-01-14") false]
                                ["mail without a date" (dissoc shipped :sent-at :estimated-delivery) false]
                                ["delivered" (assoc shipped :status :delivered) false]
                                ["returned" (assoc shipped :status :return-to-sender) false]
                                ["returned damaged" (assoc shipped :status :damaged-return) false]
                                ["no mail, however old" (assoc shipped :merchant "EXAMPLE MARKET"
                                                               :sent-at "2026-01-01T00:00:00Z") true]
                                ["no mail, delivered" (assoc shipped :merchant "Example Market"
                                                             :status :delivered) false]]]
    (is (= (if open? [shipment-id] []) (open-ids {:shipments {shipment-id (tracked shipment)}})) why)
    (is (= [shipment-id] (open-ids {:shipments {shipment-id (tracked shipment)} :pending {shipment-id {}}}))
        (str why ", with a waiting reminder")))
  (is (= [] (open-ids {}))))

(deftest an-open-shipment-comes-with-what-its-check-needs-test
  (is (= [{:shipment-id shipment-id :merchant "Bookstore" :order-id "B-1001" :tracking-code "AB123456789CD"
           :carrier "Example Express" :status :shipped :estimated-delivery "2027-03-05"
           :tracking-url page :note "Read the headline" :waiting? false}]
         (lookup/open-shipments (assoc-in state [:shipments shipment-id :shipment :carrier] "Example Express")
                                {shipment-id {"tracking_url" page "note" "Read the headline"}}
                                settings now)))
  (testing "a link saved under a former ID is still found, and the mail is named for when there is none"
    (let [source {:provider "shop" :message-id "m-1"}
          renamed (-> state
                      (update-in [:shipments shipment-id :shipment] assoc :source source :mailbox "All Mail")
                      (assoc-in [:shipments shipment-id :shipment-aliases] #{"order:bookstore:B-1001"})
                      (assoc :pending {shipment-id {}}))]
      (is (= {:source source :mailbox "All Mail" :waiting? true :tracking-url page}
             (select-keys (first (lookup/open-shipments renamed {"order:bookstore:B-1001" {"tracking_url" page}}
                                                        settings now))
                          [:tracking-url :source :mailbox :waiting?]))))))

(defn- check
  "The state, log and answer after one page check."
  ([state log reading] (check state log reading now))
  ([state log reading now]
   (let [{:keys [state log]} (lookup/record state log shipment-id reading now)]
     {:state state :log log :answer (lookup/answer state shipment-id reading settings now)})))

(deftest a-found-lookup-is-logged-beside-what-was-noted-test
  (let [before {shipment-id {"note" "Read the headline" "reason" "blocked"} "tracking:ZZ" {"status" "delivered"}}
        after (:log (check state before found))]
    (is (= (update before shipment-id merge
                   {"result" "found" "status" "in-transit" "eta" "2027-03-04" "event_at" "01/03 09:14" "reason" nil
                    "checked_at" now "tracking_url" page "carrier" "Example Express" "tracking_code" "AB123456789CD"})
           after))
    (testing "fields the page did not show are cleared, but the saved link and carrier stay"
      (is (= {"status" "delayed" "eta" nil "event_at" nil "tracking_url" page "carrier" "Example Express"}
             (select-keys (get (:log (check state after {:result :found :status :delayed})) shipment-id)
                          ["status" "eta" "event_at" "tracking_url" "carrier"]))))))

(deftest a-failed-lookup-keeps-the-shipment-the-last-status-and-the-link-test
  (let [before (check state {} found)
        after (check (:state before) (:log before) {:result :failed :reason :no-events :page "https://shop.example/app"}
                     "2027-03-02T12:00:00Z")]
    (is (= (:state before) (:state after)))
    (is (= (update (:log before) shipment-id merge
                   {"result" "failed" "reason" "no events" "checked_at" "2027-03-02T12:00:00Z"})
           (:log after)))
    (is (= {:shipment-id shipment-id :result :failed :waiting? true} (:answer after)))
    (testing "a first link is kept for the next sweep"
      (is (= {:state state
              :log {shipment-id {"result" "failed" "reason" "captcha" "checked_at" now "tracking_url" page}}
              :answer {:shipment-id shipment-id :result :failed}}
             (check state {} {:result :failed :reason :captcha :page page}))))))

(deftest lookups-logged-under-former-ids-are-joined-under-the-current-one-test
  (let [former "order:bookstore:B-1001"
        renamed (assoc-in state [:shipments shipment-id :shipment-aliases] #{former})
        log {former {"note" "Read the headline" "aliases" ["x"] "tracking_url" page "carrier" "Old Express"}
             shipment-id {"carrier" "Example Express"}}
        {joined :log} (lookup/record renamed log former {:result :found :status :shipped} now)]
    (is (= [shipment-id] (keys joined)))
    (is (= {"note" "Read the headline" "aliases" ["x"] "tracking_url" page "carrier" "Example Express"
            "status" "shipped"}
           (select-keys (get joined shipment-id) ["note" "aliases" "tracking_url" "carrier" "status"])))))

(defn- problems
  "The fields a refused lookup names, or what it returned."
  [reading]
  (try {:returned (lookup/record state {} shipment-id reading now)}
       (catch clojure.lang.ExceptionInfo refused (mapv first (:problems (ex-data refused))))))

(deftest an-unusable-lookup-is-refused-by-field-test
  (doseq [[expected reading] [[[:result] {:result nil}]
                              [[:status] (dissoc found :status)]
                              [[:status :eta] (assoc found :status "in-transit" :eta "tomorrow")]
                              [[:eta] (assoc found :eta "2027-02-30")]
                              [[:product] (assoc found :product "")]
                              [[:product] (assoc found :product (apply str (repeat 81 "x")))]
                              [[:page] (assoc found :page "carrier.example")]
                              [[:reason] {:result :failed}]
                              [[:reason :status] {:result :failed :reason :bored :status :delivered}]
                              [[:carrier] (assoc found :carrier "")]
                              [[:event-at] (assoc found :event-at 7)]]]
    (is (= expected (problems reading)) (pr-str reading)))
  (testing "a carrier page without https is accepted, because one official portal has none"
    (is (contains? (problems (assoc found :page "http://portal.example:8073/?ID=1")) :returned)))
  (is (= [:shipment-id]
         (try (lookup/record state {} "tracking:XX" found now)
              (catch clojure.lang.ExceptionInfo refused (mapv first (:problems (ex-data refused))))))))

(deftest a-page-check-answers-with-exactly-what-to-send-test
  (let [{:keys [state log answer]} (check state {} found)]
    (is (= {:shipment-id shipment-id :result :found :status :in-transit
            :send {:what in-transit-text :when "2027-03-04" :news-id (get-in answer [:send :news-id])}}
           answer))
    (is (re-matches #"[0-9a-f]{8}" (get-in answer [:send :news-id])))
    (testing "the same page answers the same until the news is acknowledged"
      (is (= answer (:answer (check state log found))))))
  (testing "a page that shows what the user knows has nothing to send"
    (is (= {:shipment-id shipment-id :result :found :status :shipped}
           (:answer (check state {} {:result :found :status :shipped}))))))

(deftest a-parcel-out-for-delivery-is-sent-by-its-alert-test
  (is (= {:shipment-id shipment-id :result :found :status :out-for-delivery :next :alerts}
         (:answer (check state {} {:result :found :status :out-for-delivery})))))

(deftest a-card-gets-a-date-only-when-it-is-after-today-where-the-user-lives-test
  (doseq [[eta moment expected] [["2027-03-02" now "2027-03-02"]
                                 ["2027-03-01" now nil]
                                 ["2027-02-28" now nil]
                                 ["2027-03-02" "2027-03-02T01:00:00Z" "2027-03-02"]
                                 ["2027-03-02" "2027-03-02T04:00:00Z" nil]]]
    (is (= expected (get-in (check state {} (assoc found :eta eta) moment) [:answer :send :when])) (str eta moment)))
  (is (= {:what "Bookstore order B-1001: Novel. Delivered. Tracking: AB123456789CD."}
         (dissoc (get-in (check state {} {:result :found :status :delivered}) [:answer :send]) :news-id))))

(deftest a-result-reported-by-an-earlier-version-is-not-told-again-test
  (let [log (fn [status eta] {shipment-id {"reported" {"result" "found" "status" status "eta" eta}}})
        send? (fn [log reading] (contains? (:answer (check state log reading)) :send))
        mark? (fn [{:keys [log]}] (contains? (get log shipment-id) "reported"))]
    (is (false? (send? (log "in-transit" "2027-03-04") found)))
    (is (true? (send? (log "in-transit" "2027-03-03") found)))
    (is (true? (send? (log "shipped" "2027-03-04") found)))
    (testing "nothing it did not tell is dropped: a withdrawn date, or a newer date that came by mail"
      (is (true? (send? (log "delayed" "2027-03-05") {:result :found :status :delayed})))
      (let [mailed (-> state
                       (update-in [:shipments shipment-id :shipment] assoc :status :in-transit :estimated-delivery "2027-03-09")
                       (assoc-in [:pending shipment-id] {:shipment-id shipment-id :what "In transit"
                                                         :fingerprint {:status :in-transit :estimated-delivery "2027-03-09"}}))]
        (is (contains? (:answer (check mailed (log "in-transit" "2027-03-05") (dissoc found :eta))) :send))))
    (testing "the old mark is used for the first reminder only, then the shared history counts"
      (let [{:keys [state log] :as first-check} (check state (log "in-transit" "2027-03-04") found)]
        (is (false? (mark? first-check)))
        (is (not (contains? (:answer (check state log found)) :send)))
        (is (contains? (:answer (check state log (assoc found :eta "2027-03-06"))) :send))))
    (testing "a check without a reminder leaves it for the next one"
      (is (true? (mark? (check state (log "in-transit" nil) {:result :failed :reason :blocked}))))
      (is (true? (mark? (check state (log "shipped" "2027-03-06") {:result :found :status :shipped})))))))

(deftest a-mark-still-in-the-log-after-an-interruption-is-retired-without-effect-test
  (let [marked {shipment-id {"reported" {"result" "found" "status" "in-transit" "eta" "2027-03-04"}}}
        {after-first :state} (check state marked found)
        repeated (check after-first marked found)
        delayed (check after-first marked {:result :found :status :delayed})
        returned (check (tracking/acknowledge-pulse (:state delayed) shipment-id {:id "1"} now "UTC") marked found)]
    (is (= [false false false]
           (mapv #(contains? (get-in % [:log shipment-id]) "reported") [repeated delayed returned])))
    (is (= in-transit-text (get-in returned [:answer :send :what])))))

(deftest news-sent-since-retires-the-mark-of-an-earlier-version-test
  (let [marked {shipment-id {"reported" {"result" "found" "status" "in-transit" "eta" "2027-03-04"}}}
        delayed (check state marked {:result :found :status :delayed})
        told (tracking/acknowledge-pulse (:state delayed) shipment-id {:id "1"} now "UTC")]
    (testing "even when the log that dropped the mark was never saved"
      (is (= in-transit-text (get-in (check told marked found) [:answer :send :what]))))))

(deftest a-new-parcel-starts-with-its-page-test
  (let [parcel-id "order:example market:1001/A"
        parcel {:merchant "Example Market" :order-id "1001/A" :status :order-confirmed :estimated-delivery "2027-03-09"}
        order {:page "https://market.example/orders/1001?parcel=A" :note "Read the headline"}
        added {:shipments {parcel-id {:shipment parcel}}}
        started (lookup/start-log {} added parcel-id order now)]
    (is (= {parcel-id {"result" "found" "status" "order-confirmed" "eta" "2027-03-09" "checked_at" now
                       "tracking_url" (:page order) "note" "Read the headline"}}
           started))
    (is (not (contains? (get (lookup/start-log {} added parcel-id (dissoc order :note) now) parcel-id) "note")))
    (testing "an entry that exists is never rewritten, whichever ID it stands under"
      (is (= started (lookup/start-log started added parcel-id (assoc order :note "Other") "2027-03-02T12:00:00Z")))
      (let [renamed {:shipments {"tracking:ZZ" {:shipment parcel :shipment-aliases #{parcel-id}}}}]
        (is (= started (lookup/start-log started renamed "tracking:ZZ" order now)))))))

(deftest forgetting-a-shipment-drops-its-lookups-under-every-id-test
  (let [renamed (assoc-in state [:shipments shipment-id :shipment-aliases] #{"order:bookstore:B-1001"})]
    (is (= {"tracking:ZZ" {}}
           (lookup/forget {shipment-id {} "order:bookstore:B-1001" {} "tracking:ZZ" {}} renamed shipment-id)))))
