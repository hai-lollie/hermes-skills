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

(def ^:private former-id "order:bookstore:B-1001")

(def ^:private order
  {:merchant "Example Market" :order "1001" :parcel "A" :product "Notebook" :status :order-confirmed
   :eta "2027-01-08" :page "https://market.example/orders/1001?parcel=A" :note "Read the headline"})

(def ^:private mailed-state
  (let [shipment {:merchant "Bookstore" :order-id "B-1001" :tracking-code "AB123456789CD" :status :shipped
                  :sent-at "2027-01-01T09:00:00Z" :source {:provider "shop" :message-id "m-1"}}
        fingerprint (select-keys shipment [:merchant :order-id :tracking-code :status])]
    {:version 1
     :shipments {mailed-id {:shipment shipment :fingerprint fingerprint :shipment-aliases #{former-id}}}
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
  "Run one command at a moment and read the EDN it prints, or why it was refused."
  [{:keys [config]} command at options]
  (try (edn/read-string (with-out-str (cli/main! (merge {:command command :config config :at at} options))))
       (catch clojure.lang.ExceptionInfo refused
         (let [{:keys [reason problems]} (ex-data refused)]
           {:refused reason :fields (mapv first problems)}))))

(defn- files!
  "The saved state and lookup log exactly as they are on disk."
  [{:keys [state-file lookup-log]}]
  (mapv #(when (.exists (io/file %)) (slurp %)) [state-file lookup-log]))

(defflow an-order-without-mail-is-followed-from-its-page-to-its-delivery-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "each change on the page is told once, and the parcel stays open however old it gets"
             [paths (flow/get-state identity)
              :let [track! (fn [command at options] (tracker-command! paths command at options))
                    lookup {:shipment-id parcel-id :result :found :status :in-transit :eta "2027-03-20"}
                    delivery {:shipment-id parcel-id :result :found :status :delivered}
                    news-id #(get-in % [:send :news-id])]
              added (flow/invoke #(track! :add-order "2027-01-02T12:00:00Z" order))
              first-files (flow/invoke #(files! paths))
              repeated (flow/invoke #(track! :add-order "2027-01-03T12:00:00Z" (assoc order :status :in-transit)))
              second-files (flow/invoke #(files! paths))
              later (flow/invoke #(track! :open-shipments "2027-03-15T12:00:00Z" {}))
              changed (flow/invoke #(track! :record-lookup "2027-03-15T12:00:00Z" lookup))
              unsent (flow/invoke #(track! :record-lookup "2027-03-15T15:00:00Z" lookup))
              told (flow/invoke #(track! :ack "2027-03-15T15:01:00Z"
                                         {:shipment-id parcel-id :pulse-id "12" :news-id (news-id changed)}))
              same (flow/invoke #(track! :record-lookup "2027-03-15T21:00:00Z" lookup))
              delivered (flow/invoke #(track! :record-lookup "2027-03-20T12:00:00Z" delivery))
              _ (flow/invoke #(track! :ack "2027-03-20T12:01:00Z" {:shipment-id parcel-id :news-id (news-id delivered)}))
              again (flow/invoke #(track! :record-lookup "2027-03-20T15:00:00Z" delivery))
              finished (flow/invoke #(track! :open-shipments "2027-03-20T15:02:00Z" {}))]
             (match? {:shipment-id parcel-id :added? true} added)
             (match? {:shipment-id parcel-id :added? false} repeated)
             (match? first-files second-files)
             (match? {:no-mail-merchants ["Example Market"]
                      :shipments [{:shipment-id parcel-id :status :order-confirmed :waiting? false
                                   :tracking-url (:page order) :note "Read the headline"}
                                  {:shipment-id mailed-id :waiting? true :source {:message-id "m-1"}}]}
                     later)
             (match? {:send {:when "2027-03-20"
                             :what "Example Market order 1001/A: Notebook. In transit. Estimated delivery: 2027-03-20."}}
                     changed)
             (match? changed unsent)
             (match? {:acknowledged parcel-id} told)
             (match? true (= {:shipment-id parcel-id :result :found :status :in-transit} same))
             (match? {:send {:what "Example Market order 1001/A: Notebook. Delivered."}} delivered)
             (match? true (= {:shipment-id parcel-id :result :found :status :delivered} again))
             (match? [mailed-id] (mapv :shipment-id (:shipments finished)))))

(defflow a-refused-page-command-changes-no-file-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "every refusal names its fields and leaves both files alone"
             [paths (flow/get-state identity)
              :let [track! (fn [command options] (tracker-command! paths command "2027-01-02T12:00:00Z" options))
                    lookup {:shipment-id mailed-id :result :found :status :in-transit :eta "2027-01-09"}
                    attempts [[:add-order (assoc order :parcel nil) :unusable-reading [:parcel]]
                              [:add-order (assoc order :merchant "Bookstore") :unusable-reading [:merchant]]
                              [:add-order (assoc order :at "NOT-A-TIME") :unusable-reading [:at]]
                              [:add-order (assoc order :at 7) :unusable-reading [:at]]
                              [:confirm-delivery {:shipment-id mailed-id :at 7} :unusable-reading [:at]]
                              [:record-lookup (assoc lookup :at "2027-01-02") :unusable-reading [:at]]
                              [:record-lookup (assoc lookup :status :gone) :unusable-reading [:status]]
                              [:record-lookup (assoc lookup :shipment-id "tracking:XX") :unknown-shipment [:shipment-id]]
                              [:ack {:shipment-id mailed-id :pulse-id "1"} :news-changed [:news-id]]
                              [:ack {:shipment-id parcel-id :news-id "00000000"} :nothing-pending [:shipment-id]]
                              [:remove-shipment {:shipment-id "tracking:XX"} :unknown-shipment [:shipment-id]]]]
              _ (flow/invoke #(track! :add-order order))
              before (flow/invoke #(files! paths))
              refusals (flow/invoke #(mapv (fn [[command options]] (track! command options)) attempts))
              after (flow/invoke #(files! paths))]
             (match? (mapv (fn [[_ _ reason fields]] {:refused reason :fields fields}) attempts) refusals)
             (match? before after)))

(defflow a-damaged-file-stops-a-command-before-it-changes-the-other-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "neither file is touched when the other cannot be read"
             [paths (flow/get-state identity)
              :let [commands [[:add-order (assoc order :parcel "B")]
                              [:record-lookup {:shipment-id mailed-id :result :found :status :in-transit}]
                              [:remove-shipment {:shipment-id mailed-id}]]
                    attempt! (fn [damaged-file]
                               (let [intact (slurp damaged-file)
                                     _ (spit damaged-file "")
                                     before (files! paths)
                                     refused (mapv (fn [[command options]]
                                                     (:refused (tracker-command! paths command "2027-01-02T12:00:00Z"
                                                                                 options)))
                                                   commands)
                                     after (files! paths)]
                                 (spit damaged-file intact)
                                 {:refused refused :unchanged? (= before after)}))]
              _ (flow/invoke #(tracker-command! paths :add-order "2027-01-02T12:00:00Z" order))
              log-damaged (flow/invoke #(attempt! (:lookup-log paths)))
              state-damaged (flow/invoke #(attempt! (:state-file paths)))]
             (match? {:refused (vec (repeat 3 :invalid-lookup-log)) :unchanged? true} log-damaged)
             (match? {:refused (vec (repeat 3 :invalid-state)) :unchanged? true} state-damaged)))

(defflow removing-a-shipment-clears-it-from-both-files-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "a cancelled order leaves the state and the log, and the other shipment stays"
             [paths (flow/get-state identity)
              before (flow/invoke #(store/read-state! (:state-file paths)))
              _ (flow/invoke #(tracker-command! paths :add-order "2027-01-02T12:00:00Z" order))
              removed (flow/invoke #(tracker-command! paths :remove-shipment "2027-01-03T12:00:00Z"
                                                      {:shipment-id parcel-id}))]
             (match? {:removed parcel-id :shipments 1 :pending 1} removed)
             (match? true (= before (store/read-state! (:state-file paths))))
             (match? true (= {} (store/read-lookups! (:lookup-log paths))))))

(defflow an-interrupted-command-is-repaired-by-running-it-again-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "when only its first file was saved, the same command completes the other and loses no news"
             [paths (flow/get-state identity)
              :let [track! (fn [command options] (tracker-command! paths command "2027-01-02T12:00:00Z" options))
                    lookup {:shipment-id mailed-id :result :found :status :in-transit :page "https://carrier.example/1"}
                    interrupted! (fn [unsaved command options]
                                   (let [file (unsaved paths)
                                         before (when (.exists (io/file file)) (slurp file))
                                         complete (track! command options)
                                         after (files! paths)]
                                     (if before (spit file before) (io/delete-file file))
                                     {:complete complete :repeated (track! command options)
                                      :repaired? (= after (files! paths))}))]
              added (flow/invoke #(interrupted! :lookup-log :add-order order))
              read (flow/invoke #(interrupted! :lookup-log :record-lookup lookup))
              removed (flow/invoke #(interrupted! :state-file :remove-shipment {:shipment-id former-id}))]
             (match? {:complete {:added? true} :repeated {:added? false} :repaired? true} added)
             (match? {:repaired? true} read)
             (match? (:complete read) (:repeated read))
             (match? string? (get-in read [:repeated :send :news-id]))
             (match? {:complete {:removed mailed-id} :repeated {:removed mailed-id} :repaired? true} removed)))

(defflow a-removal-whose-log-cannot-be-saved-can-be-run-again-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "the shipment stays known until its lookups are gone, so the second run finishes the job"
             [paths (flow/get-state identity)
              :let [remove! #(tracker-command! paths :remove-shipment "2027-01-02T12:00:00Z" {:shipment-id former-id})
                    lookup {:shipment-id mailed-id :result :failed :reason :blocked}]
              _ (flow/invoke #(tracker-command! paths :record-lookup "2027-01-02T12:00:00Z" lookup))
              failed (flow/invoke #(with-redefs [store/save-lookups! (fn [_ _]
                                                                       (throw (ex-info "disk full" {:reason :disk-full})))]
                                     (remove!)))
              repeated (flow/invoke remove!)]
             (match? {:refused :disk-full} failed)
             (match? {:removed mailed-id :shipments 0 :pending 0} repeated)
             (match? true (= {} (store/read-lookups! (:lookup-log paths))))))

(defflow every-state-a-command-saves-can-be-read-by-the-next-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "a tracker emptied by its own commands keeps working"
             [paths (flow/get-state identity)
              :let [track! (fn [command options] (tracker-command! paths command "2027-01-02T12:00:00Z" options))]
              _ (flow/invoke #(io/delete-file (:state-file paths)))
              outcomes (flow/invoke #(mapv (fn [[command options]] (:refused (track! command options)))
                                           [[:scan {}] [:pending {}] [:add-order order] [:remove-shipment {:shipment-id parcel-id}]
                                            [:pending {}] [:scan {}] [:add-order order]
                                            [:confirm-delivery {:shipment-id parcel-id}] [:pending {}] [:scan {}]
                                            [:open-shipments {}]]))]
             (match? (vec (repeat 11 nil)) outcomes)))

(defflow a-mark-of-an-earlier-version-is-used-once-even-after-an-interruption-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "running the interrupted check again retires the mark, so the same status later is news"
             [paths (flow/get-state identity)
              :let [track! (fn [command options]
                             (tracker-command! paths command "2027-01-02T12:00:00Z" (assoc options :shipment-id mailed-id)))
                    read! (fn [status] (track! :record-lookup {:result :found :status status}))
                    marked {mailed-id {"reported" {"result" "found" "status" "in-transit" "eta" nil}}}]
              _ (flow/invoke #(store/save-lookups! (:lookup-log paths) marked))
              first-read (flow/invoke #(read! :in-transit))
              _ (flow/invoke #(store/save-lookups! (:lookup-log paths) marked))
              repeated (flow/invoke #(read! :in-transit))
              log (flow/invoke #(store/read-lookups! (:lookup-log paths)))
              delayed (flow/invoke #(read! :delayed))
              _ (flow/invoke #(track! :ack {:news-id (get-in delayed [:send :news-id])}))
              returned (flow/invoke #(read! :in-transit))]
             (match? [false false] (mapv #(contains? % :send) [first-read repeated]))
             (match? false (contains? (get log mailed-id) "reported"))
             (match? {:send {:what "Bookstore order B-1001: In transit. Tracking: AB123456789CD."}} returned)))

(defflow a-parcel-known-by-another-id-is-not-added-twice-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "adding it again under its first ID changes neither file"
             [paths (flow/get-state identity)
              :let [track! (fn [command options] (tracker-command! paths command "2027-01-02T12:00:00Z" options))
                    renamed-id "tracking:ZZ000000000ZZ"]
              _ (flow/invoke #(track! :add-order order))
              _ (flow/invoke #(let [state (store/read-state! (:state-file paths))
                                    entry (assoc (get-in state [:shipments parcel-id]) :shipment-aliases #{parcel-id})]
                                (store/save-state! (:state-file paths) (str (:state-file paths) ".tmp")
                                                   (update state :shipments
                                                           (fn [shipments] (-> (dissoc shipments parcel-id)
                                                                               (assoc renamed-id entry)))))))
              _ (flow/invoke #(track! :record-lookup {:shipment-id renamed-id :result :failed :reason :blocked}))
              before (flow/invoke #(files! paths))
              repeated (flow/invoke #(track! :add-order order))
              after (flow/invoke #(files! paths))]
             (match? {:shipment-id renamed-id :added? false} repeated)
             (match? before after)))

(defflow a-date-is-ahead-by-the-users-own-clock-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "late in the evening, tomorrow is still ahead although it already began in UTC"
             [paths (flow/get-state identity)
              answer (flow/invoke #(tracker-command! paths :record-lookup "2027-01-09T01:00:00Z"
                                                     {:shipment-id mailed-id :result :found :status :in-transit
                                                      :eta "2027-01-09"}))]
             (match? {:send {:when "2027-01-09"}} answer)))

(defflow an-older-sender-cannot-acknowledge-newer-news-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "a sweep that sent an earlier text leaves the newer one waiting"
             [paths (flow/get-state identity)
              :let [track! (fn [command options]
                             (tracker-command! paths command "2027-01-02T12:00:00Z" (assoc options :shipment-id mailed-id)))
                    delayed {:result :found :status :delayed}]
              first-read (flow/invoke #(track! :record-lookup {:result :found :status :in-transit}))
              _ (flow/invoke #(track! :record-lookup delayed))
              late (flow/invoke #(track! :ack {:news-id (get-in first-read [:send :news-id])}))
              next-read (flow/invoke #(track! :record-lookup delayed))]
             (match? {:refused :news-changed} late)
             (match? {:send {:what "Bookstore order B-1001: Delivery delayed. Tracking: AB123456789CD."}} next-read)))

(defflow the-scheduler-chat-publishes-page-news-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "news read on a page leaves through the same outbox as mail, once"
             [paths (flow/get-state identity)
              :let [lookup {:shipment-id mailed-id :result :found :status :in-transit}
                    texts (atom [])]
              _ (flow/invoke #(tracker-command! paths :record-lookup "2027-01-02T12:00:00Z" lookup))
              _ (flow/invoke #(tracker-command! paths :deliver "2027-01-02T12:01:00Z"
                                                {:scheduler-publish! (fn [text] (swap! texts conj text))}))
              again (flow/invoke #(tracker-command! paths :record-lookup "2027-01-02T15:00:00Z" lookup))]
             (match? ["Bookstore order B-1001: In transit. Tracking: AB123456789CD."] (deref texts))
             (match? false (contains? again :send))))

(defflow every-list-of-reminders-prints-the-code-to-acknowledge-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "pending, scan and alerts name the news, and a former shipment ID works throughout"
             [paths (flow/get-state identity)
              :let [track! (fn [command options] (tracker-command! paths command "2027-01-02T12:00:00Z" options))]
              pending (flow/invoke #(track! :pending {}))
              scanned (flow/invoke #(track! :scan {}))
              read (flow/invoke #(track! :record-lookup {:shipment-id former-id :result :found :status :out-for-delivery}))
              alerts (flow/invoke #(track! :alerts {}))
              acknowledged (flow/invoke #(track! :ack {:shipment-id former-id :news-id (:news-id (first alerts))}))
              confirmed (flow/invoke #(track! :confirm-delivery {:shipment-id former-id}))]
             (match? [{:shipment-id mailed-id :news-id string?}] pending)
             (match? {:pending pending} scanned)
             (match? {:shipment-id mailed-id :next :alerts} read)
             (match? [{:shipment-id mailed-id :what string? :when string? :news-id string?}] alerts)
             (match? {:pending 0} acknowledged)
             (match? {:confirmed mailed-id :status :delivered} confirmed)))

(defflow a-command-that-saves-waits-for-the-one-that-is-running-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "while another process holds the lock, every command that saves is refused and changes nothing"
             [paths (flow/get-state identity)
              :let [lock-file (str (:state-file paths) ".lock")
                    holder (str "(with-open [c (java.nio.channels.FileChannel/open "
                                "(.toPath (java.io.File. " (pr-str lock-file) ")) "
                                "(into-array java.nio.file.OpenOption [java.nio.file.StandardOpenOption/CREATE "
                                "java.nio.file.StandardOpenOption/WRITE]))] "
                                "(.lock c) (println :held) (flush) (read-line))")
                    refusal! (fn [command options]
                               (:refused (tracker-command! paths command "2027-01-02T12:00:00Z" options)))]
              before (flow/invoke #(files! paths))
              outcomes (flow/invoke
                        #(let [other (process/process {:err :string} "bb" "-e" holder)]
                           (try
                             (let [held (.readLine (io/reader (:out other)))
                                   options (assoc order :shipment-id mailed-id :lock-wait-ms 60)]
                               {:held held
                                :saving (mapv (fn [command] (refusal! command options))
                                              [:fetch :scan :confirm-delivery :confirm-out-for-delivery :ack :deliver
                                               :add-order :record-lookup :remove-shipment])
                                :reading (mapv (fn [command] (refusal! command {}))
                                               [:pending :alerts :open-shipments :schedules])})
                             (finally (process/destroy-tree other)))))
              after (flow/invoke #(files! paths))]
             (match? {:held ":held" :saving (vec (repeat 9 :tracker-busy)) :reading [nil nil nil nil]} outcomes)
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

(defflow a-tracker-without-a-timezone-never-guesses-the-users-day-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "commands that need local time are refused before they save; the others still work"
             [paths (flow/get-state identity)
              :let [track! (fn [command options] (tracker-command! paths command "2027-01-02T12:00:00Z" options))
                    lookup {:shipment-id mailed-id :result :found :status :in-transit :eta "2027-01-08"}
                    news {:shipment-id mailed-id :news-id "00000000" :pulse-id "1"}
                    refusal {:refused :invalid-timezone :fields [[:schedule :timezone]]}]
              _ (flow/invoke #(spit (:config paths) (pr-str (assoc-in (edn/read-string (slurp (:config paths)))
                                                                      [:schedule :timezone] nil))))
              before (flow/invoke #(files! paths))
              refused (flow/invoke #(mapv (fn [[command options]] (track! command options))
                                          [[:schedules {}] [:scan {}] [:alerts {}] [:record-lookup lookup]
                                           [:ack news] [:deliver {}]]))
              after (flow/invoke #(files! paths))
              working (flow/invoke #(mapv (fn [[command options]] (:refused (track! command options)))
                                          [[:pending {}] [:open-shipments {}] [:add-order order]]))]
             (match? (vec (repeat 6 refusal)) refused)
             (match? before after)
             (match? [nil nil nil] working)))
