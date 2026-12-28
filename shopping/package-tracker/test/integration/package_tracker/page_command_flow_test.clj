(ns package-tracker.page-command-flow-test
  (:require [babashka.process :as process]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [package-tracker.plugin.cli :as cli]
            [package-tracker.plugin.tracking-store :as store]
            [package-tracker.workspace :as workspace]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]]))

(def ^:private parcel-id "order:example market:1001/A")

(def ^:private mailed-id "tracking:AB123456789CD")

(def ^:private order
  {:merchant "Example Market" :order "1001" :parcel "A" :product "Notebook" :status :order-confirmed
   :eta "2027-01-08" :page "https://market.example/orders/1001?parcel=A" :note "Read the headline"})

(def ^:private mailed-state
  (let [shipment {:merchant "Bookstore" :order-id "B-1001" :tracking-code "AB123456789CD" :status :shipped
                  :sent-at "2027-01-01T09:00:00Z" :source {:provider "shop" :message-id "m-1"}}
        fingerprint (select-keys shipment [:merchant :order-id :tracking-code :status])]
    {:version 1
     :shipments {mailed-id {:shipment shipment :fingerprint fingerprint}}
     :pending {mailed-id {:shipment-id mailed-id :fingerprint fingerprint :what "Bookstore order B-1001: Shipped."
                          :created-at "2027-01-01T10:00:00Z"}}}))

(defn- tracker!
  "A workspace with one mailed shipment waiting to be told and one shop that sends no mail."
  []
  (let [directory (workspace/workspace! "package-tracker-pages")
        reader-config (str directory "/reader.edn")
        paths {:config (str directory "/config.edn")
               :state-file (str directory "/tracking.edn")
               :lookup-log (str directory "/lookups.json")}]
    (spit reader-config (pr-str {:providers {} :staging-dir (str directory "/staging")}))
    (spit (:config paths) (pr-str {:schedule {:timezone "America/Sao_Paulo" :times ["03:00"]}
                                   :alerts {:lead-minutes 2}
                                   :locale-files []
                                   :messages-dir (str directory "/messages")
                                   :state-file (:state-file paths)
                                   :tempfile (str directory "/tracking.edn.tmp")
                                   :lookup-log (:lookup-log paths)
                                   :no-mail-merchants ["Example Market"]
                                   :mail {:reader-config reader-config :providers [] :lookback-days 45}}))
    (store/save-state! (:state-file paths) (str directory "/tracking.edn.tmp") mailed-state)
    (assoc paths :workspace directory)))

(defn- cleanup!
  "Delete the flow's workspace."
  [{:keys [workspace]}]
  (workspace/delete-workspace! workspace))

(defn- tracker-command!
  "Run one command at a moment and read the EDN it prints, or the reason it was refused."
  [{:keys [config]} command at options]
  (try (edn/read-string (with-out-str (cli/main! (merge {:command command :config config :at at} options))))
       (catch clojure.lang.ExceptionInfo refused {:refused (:reason (ex-data refused))})))

(defn- files!
  "The saved state and lookup log exactly as they are on disk."
  [{:keys [state-file lookup-log]}]
  (mapv #(when (.exists (io/file %)) (slurp %)) [state-file lookup-log]))

(defflow an-order-without-mail-is-followed-from-its-page-to-its-delivery-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "each change on the page is told once, and the parcel stays open however old it gets"
             [paths (flow/get-state identity)
              :let [track! (fn [command at options] (tracker-command! paths command at options))
                    lookup {:shipment-id parcel-id :result :found :status :in-transit :eta "2027-03-20"}]
              added (flow/invoke #(track! :add-order "2027-01-02T12:00:00Z" order))
              first-files (flow/invoke #(files! paths))
              repeated (flow/invoke #(track! :add-order "2027-01-03T12:00:00Z" (assoc order :status :in-transit)))
              second-files (flow/invoke #(files! paths))
              later (flow/invoke #(track! :open-shipments "2027-03-15T12:00:00Z" {}))
              changed (flow/invoke #(track! :record-lookup "2027-03-15T12:00:00Z" lookup))
              unsent (flow/invoke #(track! :record-lookup "2027-03-15T15:00:00Z" lookup))
              told (flow/invoke #(track! :ack-lookup "2027-03-15T15:01:00Z" {:shipment-id parcel-id :pulse-id "12"}))
              same (flow/invoke #(track! :record-lookup "2027-03-15T21:00:00Z" lookup))
              delivered (flow/invoke #(track! :record-lookup "2027-03-20T12:00:00Z"
                                              {:shipment-id parcel-id :result :found :status :delivered}))
              _ (flow/invoke #(track! :confirm-delivery "2027-03-20T12:01:00Z" {:shipment-id parcel-id}))
              finished (flow/invoke #(track! :open-shipments "2027-03-20T12:02:00Z" {}))]
             (match? {:shipment-id parcel-id :added? true} added)
             (match? {:shipment-id parcel-id :added? false} repeated)
             (match? first-files second-files)
             (match? {:no-mail-merchants ["Example Market"]
                      :shipments [{:shipment-id parcel-id :status :order-confirmed :waiting? false
                                   :tracking-url (:page order) :note "Read the headline"}
                                  {:shipment-id mailed-id :waiting? true :source {:message-id "m-1"}}]}
                     later)
             (match? {:notify? true :when "2027-03-20"
                      :what "Example Market order 1001/A: Notebook. In transit. Estimated delivery: 2027-03-20."}
                     changed)
             (match? changed unsent)
             (match? {:acknowledged parcel-id} told)
             (match? {:notify? false :status :in-transit} same)
             (match? {:notify? true :next :confirm-delivery} delivered)
             (match? [mailed-id] (mapv :shipment-id (:shipments finished)))))

(defflow a-refused-page-command-changes-no-file-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "a missing parcel ID, an unlisted shop, an unknown shipment or a bad status leave both files alone"
             [paths (flow/get-state identity)
              :let [track! (fn [command options] (tracker-command! paths command "2027-01-02T12:00:00Z" options))]
              _ (flow/invoke #(track! :add-order order))
              before (flow/invoke #(files! paths))
              refusals (flow/invoke #(mapv (fn [[command options]] (:refused (track! command options)))
                                           [[:add-order (assoc order :parcel nil)]
                                            [:add-order (assoc order :parcel "B" :merchant "Bookstore")]
                                            [:record-lookup {:shipment-id "tracking:XX" :result :failed :reason :blocked}]
                                            [:record-lookup {:shipment-id parcel-id :result :found :status :gone}]
                                            [:ack-lookup {:shipment-id mailed-id}]
                                            [:correct-status {:shipment-id mailed-id :status :delivered
                                                              :source :official-carrier}]
                                            [:remove-shipment {:shipment-id "tracking:XX"}]]))
              after (flow/invoke #(files! paths))]
             (match? [:unusable-reading :unusable-reading :unknown-shipment :unusable-reading :no-found-lookup
                      :use-confirm-delivery :unknown-shipment]
                     refusals)
             (match? before after)))

(defflow removing-a-shipment-clears-it-from-both-files-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "a cancelled order leaves the state and the log, and the other shipment stays"
             [paths (flow/get-state identity)
              before (flow/invoke #(store/read-state! (:state-file paths)))
              _ (flow/invoke #(tracker-command! paths :add-order "2027-01-02T12:00:00Z" order))
              removed (flow/invoke #(tracker-command! paths :remove-shipment "2027-01-03T12:00:00Z" {:shipment-id parcel-id}))]
             (match? {:removed parcel-id :shipments 1 :pending 1} removed)
             (match? true (= before (store/read-state! (:state-file paths))))
             (match? true (= {} (store/read-lookups! (:lookup-log paths))))))

(defflow a-corrected-reminder-is-not-told-again-by-the-next-lookup-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "correcting and sending a waiting reminder settles the page result it came from"
             [paths (flow/get-state identity)
              :let [track! (fn [command at options]
                             (tracker-command! paths command at (assoc options :shipment-id mailed-id)))
                    lookup {:result :found :status :in-transit :eta "2027-01-09"}]
              read (flow/invoke #(track! :record-lookup "2027-01-02T12:00:00Z" lookup))
              corrected (flow/invoke #(track! :correct-status "2027-01-02T12:01:00Z"
                                              {:status :in-transit :eta "2027-01-09" :source :official-carrier}))
              checked (flow/invoke #(track! :record-lookup "2027-01-02T12:02:00Z" lookup))
              _ (flow/invoke #(track! :ack "2027-01-02T12:03:00Z" {:pulse-id "13"}))
              again (flow/invoke #(track! :record-lookup "2027-01-02T15:00:00Z" lookup))]
             (match? {:notify? false :next :correct-status} read)
             (match? {:corrected mailed-id :status :in-transit :pending 1} corrected)
             (match? {:notify? false :next :deliver-pending} checked)
             (match? {:notify? false :status :in-transit} again)
             (match? false (contains? again :next))
             (match? {mailed-id {"reported" {"status" "in-transit" "eta" "2027-01-09"}}}
                     (store/read-lookups! (:lookup-log paths)))))

(defflow the-scheduler-chat-settles-page-results-too-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "a reminder published in the chat marks the same page result as told"
             [paths (flow/get-state identity)
              _ (flow/invoke #(tracker-command! paths :record-lookup "2027-01-02T12:00:00Z"
                                                {:shipment-id mailed-id :result :found :status :shipped}))
              published (flow/invoke #(let [texts (atom [])]
                                        (tracker-command! paths :deliver "2027-01-02T12:01:00Z"
                                                          {:scheduler-publish! (fn [text] (swap! texts conj text))})
                                        @texts))]
             (match? 1 (count published))
             (match? {mailed-id {"reported" {"status" "shipped" "eta" nil}}}
                     (store/read-lookups! (:lookup-log paths)))))

(defflow a-command-that-saves-waits-for-the-one-that-is-running-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "while another process holds the lock, every command that saves is refused and changes nothing"
             [paths (flow/get-state identity)
              :let [lock-file (str (:state-file paths) ".lock")
                    holder (str "(with-open [c (java.nio.channels.FileChannel/open (.toPath (java.io.File. " (pr-str lock-file)
                                ")) (into-array java.nio.file.OpenOption [java.nio.file.StandardOpenOption/CREATE "
                                "java.nio.file.StandardOpenOption/WRITE]))] (.lock c) (println :held) (flush) (read-line))")]
              before (flow/invoke #(files! paths))
              outcomes (flow/invoke
                        #(let [other (process/process {:err :string} "bb" "-e" holder)]
                           (try
                             (let [held (.readLine (io/reader (:out other)))]
                               {:held held
                                :saving (mapv (fn [command]
                                                (:refused (tracker-command! paths command "2027-01-02T12:00:00Z"
                                                                            (assoc order :shipment-id mailed-id :lock-wait-ms 60))))
                                              [:fetch :scan :confirm-delivery :confirm-out-for-delivery :ack :deliver
                                               :add-order :record-lookup :ack-lookup :correct-status :remove-shipment])
                                :reading (mapv (fn [command]
                                                 (:refused (tracker-command! paths command "2027-01-02T12:00:00Z" {})))
                                               [:pending :alerts :open-shipments :schedules])})
                             (finally (process/destroy-tree other)))))
              after (flow/invoke #(files! paths))]
             (match? {:held ":held" :saving (vec (repeat 11 :tracker-busy)) :reading [nil nil nil nil]} outcomes)
             (match? before after)))

(defflow parcels-added-at-the-same-moment-are-all-kept-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "ten commands adding ten parcels at once lose none in either file"
             [paths (flow/get-state identity)
              :let [parcels (mapv #(str "P" %) (range 10))
                    ids (into #{} (map #(str "order:example market:1001/" %)) parcels)
                    add! (fn [parcel]
                           (with-out-str (cli/main! (merge order {:command :add-order :parcel parcel
                                                                  :config (:config paths)}))))]
              _ (flow/invoke #(run! deref (mapv (fn [parcel] (future (add! parcel))) parcels)))]
             (match? true (= (conj ids mailed-id) (set (keys (:shipments (store/read-state! (:state-file paths)))))))
             (match? true (= ids (set (keys (store/read-lookups! (:lookup-log paths))))))))
