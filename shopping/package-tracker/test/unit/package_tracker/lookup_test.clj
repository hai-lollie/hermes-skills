(ns package-tracker.lookup-test
  (:require [clojure.test :refer [deftest is testing]]
            [package-tracker.logic.lookup :as lookup]))

(def ^:private now "2027-03-01T12:00:00Z")

(def ^:private settings {:lookback-days 45 :no-mail-merchants ["Example Market"]})

(def ^:private shipment-id "tracking:AB123456789CD")

(defn- tracked
  "A stored shipment whose given status and date the user already knows."
  [shipment]
  {:shipment shipment
   :last-notified-fingerprint (select-keys shipment [:status :estimated-delivery])})

(def ^:private shipped
  {:merchant "Bookstore" :order-id "B-1001" :tracking-code "AB123456789CD" :product-name "Novel" :status :shipped
   :sent-at "2027-02-20T09:00:00Z" :estimated-delivery "2027-03-05"})

(def ^:private state {:shipments {shipment-id (tracked shipped)} :pending {}})

(def ^:private page "https://carrier.example/track?code=AB123456789CD")

(defn- open-ids
  "The IDs of the shipments a sweep must check."
  [state]
  (mapv :shipment-id (lookup/open-shipments state {} settings now)))

(deftest open-shipments-are-the-recent-the-waiting-and-those-without-mail-test
  (doseq [[why shipment open?] [["recent mail" shipped true]
                                ["the last moment of the window" (assoc shipped :sent-at "2027-01-15T12:00:00Z") true]
                                ["older mail" (assoc shipped :sent-at "2027-01-15T11:59:59Z") false]
                                ["mail without a date" (dissoc shipped :sent-at) false]
                                ["delivered" (assoc shipped :status :delivered) false]
                                ["returned" (assoc shipped :status :return-to-sender) false]
                                ["returned damaged" (assoc shipped :status :damaged-return) false]
                                ["no mail, however old" (assoc shipped :merchant "EXAMPLE MARKET"
                                                               :sent-at "2026-01-01T00:00:00Z") true]
                                ["no mail, delivered" (assoc shipped :merchant "Example Market" :status :delivered) false]]]
    (is (= (if open? [shipment-id] []) (open-ids {:shipments {shipment-id (tracked shipment)}})) why)
    (is (= [shipment-id] (open-ids {:shipments {shipment-id (tracked shipment)} :pending {shipment-id {}}}))
        (str why ", with a waiting reminder")))
  (is (= [] (open-ids {}))))

(deftest an-open-shipment-comes-with-what-its-check-needs-test
  (is (= [{:shipment-id shipment-id :merchant "Bookstore" :order-id "B-1001" :tracking-code "AB123456789CD"
           :carrier "Example Express" :status :shipped :estimated-delivery "2027-03-05"
           :tracking-url page :note "Read the headline" :waiting? false}]
         (lookup/open-shipments (assoc-in state [:shipments shipment-id :shipment :carrier] "Example Express")
                                {shipment-id {"tracking_url" page "note" "Read the headline" "reported" {}}}
                                settings now)))
  (testing "a link saved under a former ID is still found, and its mail is named when there is no link"
    (let [source {:provider "shop" :message-id "m-1"}
          renamed (update-in state [:shipments shipment-id] assoc
                             :shipment-aliases #{"order:bookstore:B-1001"})]
      (is (= page (:tracking-url (first (lookup/open-shipments renamed {"order:bookstore:B-1001" {"tracking_url" page}}
                                                               settings now)))))
      (is (= {:source source :mailbox "All Mail" :waiting? true}
             (select-keys (first (lookup/open-shipments (-> state
                                                            (update-in [:shipments shipment-id :shipment] assoc
                                                                       :source source :mailbox "All Mail")
                                                            (assoc :pending {shipment-id {}}))
                                                        {} settings now))
                          [:tracking-url :source :mailbox :waiting?]))))))

(def ^:private found {:result :found :status :in-transit :eta "2027-03-04" :event-at "01/03 09:14" :page page
                      :carrier "Example Express"})

(deftest a-found-lookup-is-logged-without-touching-what-was-reported-or-noted-test
  (let [before {shipment-id {"note" "Read the headline" "reason" "blocked" "pulse_id" "7"
                             "reported" {"result" "found" "status" "shipped" "eta" nil}}
                "tracking:ZZ" {"status" "delivered"}}]
    (is (= (update before shipment-id merge
                   {"result" "found" "status" "in-transit" "eta" "2027-03-04" "event_at" "01/03 09:14" "reason" nil
                    "checked_at" now "tracking_url" page "carrier" "Example Express" "tracking_code" "AB123456789CD"})
           (lookup/log-lookup before state shipment-id found now)))
    (testing "fields the page did not show are cleared, but the saved link and carrier stay"
      (let [again (lookup/log-lookup (lookup/log-lookup before state shipment-id found now) state shipment-id
                                     {:result :found :status :delayed} "2027-03-02T12:00:00Z")]
        (is (= {"status" "delayed" "eta" nil "event_at" nil "tracking_url" page "carrier" "Example Express"}
               (select-keys (get again shipment-id) ["status" "eta" "event_at" "tracking_url" "carrier"])))))))

(deftest a-failed-lookup-keeps-the-last-status-and-link-test
  (let [before (lookup/log-lookup {} state shipment-id found now)
        later "2027-03-02T12:00:00Z"]
    (is (= (update before shipment-id merge {"result" "failed" "reason" "no events" "checked_at" later})
           (lookup/log-lookup before state shipment-id
                              {:result :failed :reason :no-events :page "https://shop.example/app"} later)))
    (testing "a first link is kept for the next sweep"
      (is (= {shipment-id {"result" "failed" "reason" "captcha" "checked_at" now "tracking_url" page}}
             (lookup/log-lookup {} state shipment-id {:result :failed :reason :captcha :page page} now))))))

(deftest a-lookup-under-a-former-id-moves-to-the-current-one-test
  (let [former "order:bookstore:B-1001"
        renamed (assoc-in state [:shipments shipment-id :shipment-aliases] #{former})
        log (lookup/log-lookup {former {"note" "Read the headline"}} renamed former found now)]
    (is (= [shipment-id] (keys log)))
    (is (= ["Read the headline" "in-transit"] ((juxt #(get % "note") #(get % "status")) (get log shipment-id))))))

(defn- problems
  "The fields a refused lookup names, or the log it returned."
  [reading]
  (try {:returned (lookup/log-lookup {} state shipment-id reading now)}
       (catch clojure.lang.ExceptionInfo refused
         (or (some->> (:problems (ex-data refused)) (mapv first))
             (:reason (ex-data refused))))))

(deftest an-unusable-lookup-is-refused-by-field-test
  (doseq [[expected reading] {[:result] {:result nil}
                              [:status] (dissoc found :status)
                              [:status :eta] (assoc found :status "in-transit" :eta "tomorrow")
                              [:page] (assoc found :page "carrier.example")
                              [:reason] {:result :failed}
                              [:reason :status] {:result :failed :reason :bored :status :delivered}
                              [:carrier] (assoc found :carrier "")
                              [:event-at] (assoc found :event-at 7)}]
    (is (= expected (problems reading)) (pr-str reading)))
  (testing "a carrier page without https is accepted, because one official portal has none"
    (is (contains? (problems (assoc found :page "http://portal.example:8073/?ID=1")) :returned)))
  (is (= :unknown-shipment
         (try (lookup/log-lookup {} state "tracking:XX" found now)
              (catch clojure.lang.ExceptionInfo refused (:reason (ex-data refused)))))))

(defn- outcome
  "What the user should hear after one lookup, and the next step."
  [state log reading]
  (dissoc (lookup/outcome state (lookup/log-lookup log state shipment-id reading now) shipment-id now) :shipment-id))

(defn- reported
  "A log in which the user was told a status and date from a tracking page."
  [status eta]
  {shipment-id {"reported" {"result" "found" "status" status "eta" eta}}})

(deftest only-a-status-or-date-the-user-has-not-heard-is-news-test
  (is (= {:result :found :status :in-transit :notify? true :when "2027-03-04"
          :what "Bookstore order B-1001: Novel. In transit. Tracking: AB123456789CD. Estimated delivery: 2027-03-04."}
         (outcome state {} (dissoc found :carrier))))
  (doseq [[why log reading news?] [["told from this page" (reported "in-transit" "2027-03-04") found false]
                                   ["told by mail" {} {:result :found :status :shipped :eta "2027-03-05"} false]
                                   ["a new date" (reported "in-transit" "2027-03-03") found true]
                                   ["a new status" (reported "shipped" "2027-03-04") found true]
                                   ["back to the mailed status" (reported "delayed" "2027-03-05")
                                    {:result :found :status :shipped :eta "2027-03-05"} true]
                                   ["a failed check" {} {:result :failed :reason :blocked} false]]]
    (is (= news? (:notify? (outcome state log reading))) why)
    (is (= news? (contains? (outcome state log reading) :what)) why)))

(deftest a-card-gets-a-date-only-when-it-is-still-ahead-test
  (doseq [[eta expected] {"2027-03-02" "2027-03-02" "2027-03-01" nil "2027-02-28" nil nil nil}]
    (is (= expected (:when (outcome state {} (assoc found :eta eta)))) (pr-str eta))))

(deftest a-delivery-is-news-and-has-its-own-command-test
  (is (= {:result :found :status :delivered :notify? true :next :confirm-delivery
          :what "Bookstore order B-1001: Novel. Delivered. Tracking: AB123456789CD."}
         (outcome state {} {:result :found :status :delivered :eta "2027-03-04"})))
  (is (= {:result :found :status :delivered :notify? false :next :confirm-delivery}
         (outcome state (reported "delivered" nil) {:result :found :status :delivered}))))

(deftest out-for-delivery-is-left-to-its-alert-unless-only-the-date-moved-test
  (let [out {:result :found :status :out-for-delivery :eta "2027-03-02"}
        alerted (assoc-in state [:shipments shipment-id :out-for-delivery-alerted-at] now)
        next-step {:result :found :status :out-for-delivery :notify? false :next :confirm-out-for-delivery}]
    (is (= next-step (outcome state {} out)))
    (is (= next-step (outcome alerted (reported "out-for-delivery" "2027-03-02") out)))
    (is (= next-step (outcome alerted (reported "out-for-delivery" "2027-03-01") (dissoc out :eta))))
    (is (= [true "2027-03-02" :confirm-out-for-delivery]
           ((juxt :notify? :when :next) (outcome alerted (reported "out-for-delivery" "2027-03-01") out))))
    (testing "before any page was reported, the date is compared with the mailed one"
      (is (false? (:notify? (outcome (assoc-in alerted [:shipments shipment-id :shipment :estimated-delivery] "2027-03-02")
                                     {} out))))
      (is (true? (:notify? (outcome alerted {} out)))))))

(deftest a-waiting-reminder-is-sent-corrected-or-left-never-told-twice-test
  (let [waiting (assoc-in state [:pending shipment-id :fingerprint] {:status :delayed :estimated-delivery "2027-03-08"})]
    (doseq [[expected reading] {:deliver-pending {:result :found :status :delayed :eta "2027-03-08"}
                                :correct-status {:result :found :status :in-transit :eta "2027-03-08"}
                                :leave-pending {:result :found :status :delayed}}]
      (is (= {:result :found :status (:status reading) :notify? false :next expected}
             (outcome waiting {} reading))
          (pr-str reading)))
    (testing "a new date alone is a correction, and a failed check leaves the reminder waiting"
      (is (= :correct-status (:next (outcome waiting {} {:result :found :status :delayed :eta "2027-03-09"}))))
      (is (= {:result :failed :notify? false :next :leave-pending}
             (outcome waiting {} {:result :failed :reason :blocked}))))
    (testing "a return needs no date"
      (is (= :deliver-pending
             (:next (outcome (assoc-in waiting [:pending shipment-id :fingerprint :status] :return-to-sender) {}
                             {:result :found :status :return-to-sender}))))
      (is (= :correct-status (:next (outcome waiting {} {:result :found :status :return-to-sender})))))))

(deftest a-return-first-seen-on-a-page-is-recorded-before-it-is-told-test
  (doseq [status [:return-to-sender :damaged-return]]
    (is (= {:result :found :status status :notify? false :next :correct-status}
           (outcome state {} {:result :found :status status})))))

(deftest acknowledging-a-lookup-marks-exactly-what-the-page-showed-test
  (let [log (lookup/log-lookup (reported "shipped" nil) state shipment-id found now)]
    (is (= (-> log
               (assoc-in [shipment-id "reported"] {"result" "found" "status" "in-transit" "eta" "2027-03-04"})
               (assoc-in [shipment-id "pulse_id"] "12"))
           (lookup/acknowledge log state shipment-id "12")))
    (is (= (assoc-in log [shipment-id "reported"] {"result" "found" "status" "in-transit" "eta" "2027-03-04"})
           (lookup/acknowledge log state shipment-id nil)))
    (is (= false (:notify? (lookup/outcome state (lookup/acknowledge log state shipment-id nil) shipment-id now))))
    (testing "a failed or missing lookup has nothing to acknowledge"
      (doseq [log [{} (lookup/log-lookup log state shipment-id {:result :failed :reason :blocked} now)]]
        (is (= :no-found-lookup
               (try (lookup/acknowledge log state shipment-id nil)
                    (catch clojure.lang.ExceptionInfo refused (:reason (ex-data refused))))))))))

(deftest a-reminder-just-sent-settles-the-same-page-result-test
  (let [told (fn [status eta]
               (assoc-in state [:shipments shipment-id :last-notified-fingerprint]
                         {:status status :estimated-delivery eta}))
        log (lookup/log-lookup (reported "shipped" nil) state shipment-id found now)
        settled {"result" "found" "status" "in-transit" "eta" "2027-03-04"}]
    (is (= (assoc-in log [shipment-id "reported"] settled)
           (lookup/settle log (told :in-transit "2027-03-04") shipment-id)))
    (testing "a page without a date settles too, and the same page is then no news"
      (let [undated (lookup/log-lookup {} state shipment-id (dissoc found :eta) now)
            after (lookup/settle undated (told :in-transit "2027-03-04") shipment-id)]
        (is (= {"result" "found" "status" "in-transit" "eta" nil} (get-in after [shipment-id "reported"])))
        (is (false? (:notify? (lookup/outcome state after shipment-id now))))
        (is (= after (lookup/settle undated (told :in-transit nil) shipment-id)))))
    (testing "another status, another date, a failed check or no check leaves the log alone"
      (doseq [[log state] [[log (told :shipped "2027-03-04")]
                           [log (told :in-transit "2027-03-05")]
                           [(assoc-in log [shipment-id "result"] "failed") (told :in-transit "2027-03-04")]
                           [{} (told :in-transit nil)]]]
        (is (= log (lookup/settle log state shipment-id)))))))

(deftest a-new-parcel-starts-with-its-page-and-what-the-user-knows-test
  (let [parcel-id "order:example market:1001/A"
        parcel {:merchant "Example Market" :order-id "1001/A" :status :order-confirmed :estimated-delivery "2027-03-09"}
        order {:page "https://market.example/orders/1001?parcel=A" :note "Read the headline"}
        started (lookup/start-log {} parcel-id parcel order now)]
    (is (= {parcel-id {"result" "found" "status" "order-confirmed" "eta" "2027-03-09" "checked_at" now
                       "tracking_url" (:page order) "note" "Read the headline"
                       "reported" {"result" "found" "status" "order-confirmed" "eta" "2027-03-09"}}}
           started))
    (is (not (contains? (get (lookup/start-log {} parcel-id parcel (dissoc order :note) now) parcel-id) "note")))
    (testing "an entry that exists is never rewritten"
      (is (= started (lookup/start-log started parcel-id (assoc parcel :status :in-transit) order "2027-03-02T12:00:00Z"))))))

(deftest forgetting-a-shipment-drops-its-lookups-under-every-id-test
  (let [renamed (assoc-in state [:shipments shipment-id :shipment-aliases] #{"order:bookstore:B-1001"})]
    (is (= {"tracking:ZZ" {}}
           (lookup/forget {shipment-id {} "order:bookstore:B-1001" {} "tracking:ZZ" {}} renamed shipment-id)))))
