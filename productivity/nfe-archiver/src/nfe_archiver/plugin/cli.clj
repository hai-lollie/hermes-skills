(ns nfe-archiver.plugin.cli
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.walk :as walk]
            [nfe-archiver.logic.archive :as archive]
            [nfe-archiver.logic.fiscal-document :as fiscal-document]
            [nfe-archiver.logic.mail-message :as mail-message]
            [nfe-archiver.plugin.destination :as destination]
            [nfe-archiver.plugin.download :as download]
            [nfe-archiver.plugin.mail-reader :as mail-reader]
            [nfe-archiver.plugin.pdf :as pdf]
            [nfe-archiver.plugin.state-store :as store])
  (:import [java.nio.charset StandardCharsets]
           [java.util UUID]))

(defn- expand-runtime-paths
  "Expand HERMES_HOME inside configured runtime paths."
  [settings]
  (let [hermes-home (or (System/getenv "HERMES_HOME")
                        (str (System/getProperty "user.home") "/.hermes"))]
    (walk/postwalk #(if (string? %) (str/replace % "${HERMES_HOME}" hermes-home) %) settings)))

(defn- merge-settings
  "Merge local settings without discarding nested public siblings."
  [public-settings local-settings]
  (merge-with (fn [public-value local-value]
                (if (and (map? public-value) (map? local-value))
                  (merge-settings public-value local-value)
                  local-value))
              public-settings local-settings))

(defn- beside-config
  "A path relative to the config file's directory, or the path itself when absolute."
  [config-file path]
  (if (.isAbsolute (io/file path))
    path
    (str (.normalize (.toPath (io/file (.getParentFile (.getAbsoluteFile config-file)) path))))))

(defn- load-settings!
  "Load public settings and an optional config.local.edn override."
  [config-path]
  (let [config-file (io/file config-path)
        local-file (io/file (.getParentFile (.getAbsoluteFile config-file)) "config.local.edn")
        public-settings (edn/read-string (slurp config-file))
        local-settings (when (.exists local-file) (edn/read-string (slurp local-file)))
        settings (expand-runtime-paths (merge-settings public-settings local-settings))]
    (cond-> settings
      (get-in settings [:mail :reader-config])
      (update-in [:mail :reader-config] #(beside-config config-file %)))))

(def ^:private default-max-envelopes
  "Messages read per provider and query when config.edn sets no cap."
  5000)

(defn- message-directory
  "Return a stable private runtime directory for one message."
  [settings message]
  (let [seed (.getBytes (:message-id message) StandardCharsets/UTF_8)]
    (str (:runtime-dir settings) "/downloads/" (UUID/nameUUIDFromBytes seed))))

(defn- pdf-attachments
  "Select only attached PDF parts from one message."
  [message]
  (filter mail-message/pdf-attachment? (:parts message)))

(defn- download-path!
  "Reserve a unique immutable PDF path for one download version."
  [settings message prefix]
  (str (message-directory settings message) "/" prefix "-" (UUID/randomUUID) ".pdf"))

(defn- attachment-files!
  "Download attached PDFs into the message's private runtime directory."
  [settings {:keys [message] :as candidate}]
  (let [attempts (mapv (fn [attachment]
                         (try
                           (let [destination (download-path! settings message
                                                             (str "attachment-" (:id attachment)))]
                             {:path (:path (download/save-pdf!
                                            destination
                                            (mail-reader/attachment-bytes! candidate attachment)))})
                           (catch Exception _
                             {:error {:message-id (:message-id message)
                                      :reason :attachment-failed}})))
                       (pdf-attachments message))]
    {:paths (vec (keep :path attempts))
     :errors (vec (keep :error attempts))}))

(defn- link-files!
  "Download direct-link PDFs and keep unsupported challenges separate."
  [settings message]
  (let [attempts (map-indexed
                  (fn [index link]
                    (try
                      {:path (:path (download/download-pdf!
                                     link
                                     (download-path! settings message (str "link-" index))))}
                      (catch clojure.lang.ExceptionInfo exception
                        (if (= :unsupported-download (:reason (ex-data exception)))
                          {:challenge {:message-id (:message-id message) :url link}}
                          {:error {:message-id (:message-id message)
                                   :reason (or (:reason (ex-data exception)) :download-failed)}}))
                      (catch Exception _
                        {:error {:message-id (:message-id message) :reason :download-failed}})))
                  (mail-message/fiscal-links message))]
    {:paths (vec (keep :path attempts))
     :challenges (vec (keep :challenge attempts))
     :errors (vec (keep :error attempts))}))

(defn- archive-pdf!
  "Turn one downloaded PDF into a named outbox entry when fiscal."
  [settings handler message pdf-path]
  (when-let [document (fiscal-document/read-fiscal-document
                       (pdf/read-pdf-text! pdf-path)
                       (get-in settings [:classification :health-terms]))]
    (let [named (mail-message/name-fiscal-document document message (:naming settings))]
      (merge (destination/upload-policy handler)
             (assoc (select-keys named [:fiscal-id :issuer-id :issued-on :recipient-id :category :friendly-name])
                    :local-path pdf-path
                    :remote-path (destination/remote-path handler named)
                    :sha256 (store/file-sha256! pdf-path))))))

(defn- archive-file-safely!
  "Isolate one unreadable or non-fiscal PDF from the rest of the sweep."
  [settings handler message pdf-path]
  (try
    (if-let [entry (archive-pdf! settings handler message pdf-path)]
      {:entry entry}
      {:delete-path pdf-path})
    (catch Exception _
      {:delete-path pdf-path
       :error {:message-id (:message-id message) :reason :invalid-pdf}})))

(defn- message-files!
  "Collect attached and direct-link PDFs for one candidate message."
  [settings {:keys [message] :as candidate}]
  (let [attachments (attachment-files! settings candidate)
        links (link-files! settings message)]
    {:message message
     :paths (into (:paths attachments) (:paths links))
     :attached (:paths attachments)
     :challenges (:challenges links)
     :link-errors (:errors links)
     :errors (:errors attachments)}))

(defn- unresolved-links
  "Link problems, setting aside mail whose attached invoice was already read."
  [collected-files outcomes]
  (let [attached (into #{} (mapcat :attached) collected-files)
        read-ids (into #{}
                       (comp (filter #(attached (:local-path (:entry %)))) (map :message-id))
                       outcomes)
        covered? (comp read-ids :message-id :message)
        open (remove covered? collected-files)]
    {:challenges (vec (mapcat :challenges open))
     :errors (vec (mapcat :link-errors open))
     :covered (count (mapcat #(concat (:challenges %) (:link-errors %))
                             (filter covered? collected-files)))}))

(defn- pending-copy!
  "How a new download relates to the pending PDF of the same fiscal ID."
  [state {:keys [fiscal-id local-path]}]
  (let [{old-path :local-path old-sha256 :sha256} (get-in state [:pending fiscal-id])]
    (cond
      (not (and old-path (.exists (io/file old-path)))) :new
      (not= old-sha256 (store/file-sha256! old-path)) :changed
      (fiscal-document/same-printed-content? (pdf/read-pdf-text! old-path)
                                             (pdf/read-pdf-text! local-path)) :same
      :else :revised)))

(defn- record-entries!
  "Add downloads to the outbox, keeping an equal pending copy and reporting changed ones."
  [state outcomes]
  (reduce (fn [result {:keys [entry message-id]}]
            (let [relation (pending-copy! (:state result) entry)
                  pending (get-in result [:state :pending (:fiscal-id entry)])
                  kept (if (= :same relation)
                         (merge entry (select-keys pending [:local-path :sha256]))
                         entry)]
              (cond-> (update result :state archive/record-document kept)
                (= :revised relation) (-> (update :revised inc)
                                          (update :superseded conj (:local-path pending)))
                (= :changed relation) (update :errors conj {:message-id message-id
                                                            :reason :changed-local-pdf}))))
          {:state state :revised 0 :superseded [] :errors []}
          (filter :entry outcomes)))

(defn- clean-superseded-files!
  "Delete downloads that are no longer pending uploads."
  [paths state]
  (let [active-paths (into #{} (map :local-path) (vals (:pending state)))]
    (doseq [pdf-path (set paths)
            :when (not (contains? active-paths pdf-path))]
      (io/delete-file pdf-path true))))

(defn- plan-challenges!
  "Read preserved challenge references from the current private plan."
  [settings]
  (if (.exists (io/file (:plan-file settings)))
    (:challenges (edn/read-string (slurp (:plan-file settings))))
    []))

(defn- write-plan!
  "Write the current pending entries and preserved challenges."
  [settings state challenges]
  (store/save-state! (:plan-file settings)
                     (str (:plan-file settings) ".tmp")
                     {:pending (vec (vals (:pending state)))
                      :challenges challenges}))

(defn- archive-mail!
  "Collect fiscal PDFs and persist the pending browser-upload plan."
  [options settings]
  (let [mail-providers (or (:mail-providers options)
                           (mail-reader/configured-providers! (:mail settings)))
        handler (destination/destination-handler settings options)
        collected (mail-reader/fiscal-candidates! mail-providers
                                                  (mail-message/search-queries
                                                   (get-in settings [:mail :queries])
                                                   (get-in settings [:mail :search-terms]))
                                                  (or (get-in settings [:mail :max-envelopes]) default-max-envelopes))
        collected-files (mapv #(message-files! settings %) (:candidates collected))
        outcomes (vec (mapcat (fn [{:keys [message paths]}]
                                (mapv #(assoc (archive-file-safely! settings handler message %)
                                              :message-id (:message-id message))
                                      paths))
                              collected-files))
        {:keys [challenges covered] :as links} (unresolved-links collected-files outcomes)
        errors (into (:errors collected)
                     (concat (mapcat :errors collected-files) (:errors links) (keep :error outcomes)))]
    (doseq [pdf-path (keep :delete-path outcomes)]
      (io/delete-file pdf-path true))
    (let [recorded (store/with-state-lock!
                     (:state-file settings)
                     (fn []
                       (let [{next-state :state :as recorded}
                             (record-entries! (store/read-state! (:state-file settings)) outcomes)]
                         (store/save-state! (:state-file settings) (:tempfile settings) next-state)
                         (clean-superseded-files! (concat (:superseded recorded)
                                                          (keep (comp :local-path :entry) outcomes))
                                                  next-state)
                         (write-plan! settings next-state challenges)
                         recorded)))
          summary (cond-> {:pending (count (:pending (:state recorded)))
                           :challenges (count challenges)
                           :errors (into errors (:errors recorded))
                           :coverage (:coverage collected)}
                    (pos? (:revised recorded)) (assoc :revised (:revised recorded))
                    (pos? covered) (assoc :covered-links covered))]
      (println (pr-str summary))
      summary)))

(defn- valid-verification-time?
  "Require an ISO-8601 timestamp with an explicit offset."
  [verified-at]
  (and (string? verified-at)
       (try
         (java.time.OffsetDateTime/parse verified-at)
         true
         (catch java.time.format.DateTimeParseException _
           false))))

(defn- changed-pdf!
  "True when the local file no longer holds the uploaded content."
  [local-path sha256]
  (not= sha256 (store/file-sha256! local-path)))

(defn- delete-archived-pdf!
  "Delete a committed local PDF, keeping one that changed since its upload."
  [local-path sha256]
  (when (and local-path (.exists (io/file local-path)))
    (when (changed-pdf! local-path sha256)
      (throw (ex-info "The archived local PDF changed and was kept"
                      {:reason :changed-local-pdf})))
    (try
      (io/delete-file local-path)
      (catch Exception exception
        (throw (ex-info "The archived local PDF could not be deleted"
                        {:reason :cleanup-failed} exception))))))

(defn- acknowledge-upload!
  "Archive one verified upload and remove its local PDF."
  [options settings]
  (when-not (valid-verification-time? (:verified-at options))
    (throw (ex-info "A valid verification timestamp is required"
                    {:reason :invalid-verification})))
  (let [expected-sha256 (or (:sha256 options) (get-in options [:delivery :document :sha256]))
        expected-remote-path (or (:remote-path options)
                                 (get-in options [:delivery :document :remote-path]))
        plan-error (atom nil)]
    (when-not expected-sha256
      (throw (ex-info "A fiscal document fingerprint is required"
                      {:reason :missing-verification-fingerprint})))
    (when-not expected-remote-path
      (throw (ex-info "A fiscal document destination is required"
                      {:reason :missing-verification-destination})))
    (let [next-state
          (store/with-state-lock!
            (:state-file settings)
            (fn []
              (let [state (store/read-state! (:state-file settings))
                    fiscal-id (:fiscal-id options)
                    pending (get-in state [:pending fiscal-id])
                    local-path (:local-path pending)]
                (when-not (and (= expected-sha256 (:sha256 pending))
                               (= expected-remote-path (:remote-path pending)))
                  (throw (ex-info "The pending fiscal document version has changed"
                                  {:reason :changed-pending-document})))
                (when (and local-path (changed-pdf! local-path expected-sha256))
                  (throw (ex-info "The pending fiscal PDF content has changed"
                                  {:reason :changed-pending-document})))
                (let [handler (destination/destination-handler settings options)
                      evidence (assoc (select-keys options [:destination-confirmed :verified-at :size :delivery])
                                      :document pending)
                      verification-result (destination/verify! handler evidence)]
                  (when-not (true? (:verified verification-result))
                    (throw (ex-info "The destination has not verified this fiscal document"
                                    {:reason :unverified-destination})))
                  (when (and local-path (changed-pdf! local-path expected-sha256))
                    (throw (ex-info "The pending fiscal PDF changed during verification"
                                    {:reason :changed-pending-document})))
                  (let [verified-at (if-let [verification-time! (:verification-time! options)]
                                      (verification-time!)
                                      (:verified-at options))]
                    (when-not (valid-verification-time? verified-at)
                      (throw (ex-info "A valid verification timestamp is required"
                                      {:reason :invalid-verification})))
                    (let [verification (cond-> {:verified-at verified-at}
                                         (:size options) (assoc :size (:size options)))
                          next-state (archive/acknowledge-document state fiscal-id verification)]
                      (store/save-state! (:state-file settings) (:tempfile settings) next-state)
                      (try
                        (write-plan! settings next-state (plan-challenges! settings))
                        (catch Exception _
                          (reset! plan-error :write-failed)))
                      (delete-archived-pdf! local-path expected-sha256)
                      next-state))))))
          summary (cond-> {:pending (count (:pending next-state))
                           :archived (count (:archived next-state))}
                    @plan-error (assoc :plan-error @plan-error))]
      (println (pr-str summary))
      summary)))

(defn- record-delivery-statuses!
  "Keep undelivered statuses in the private state and plan; return any write error."
  [settings statuses]
  (when-let [undelivered (seq (remove (comp #{:delivered} second) statuses))]
    (store/with-state-lock!
      (:state-file settings)
      (fn []
        (let [state (store/read-state! (:state-file settings))
              next-state (reduce (fn [current [fiscal-id status]]
                                   (cond-> current
                                     (get-in current [:pending fiscal-id])
                                     (assoc-in [:pending fiscal-id :delivery-status] status)))
                                 state
                                 undelivered)]
          (store/save-state! (:state-file settings) (:tempfile settings) next-state)
          (try
            (write-plan! settings next-state (plan-challenges! settings))
            nil
            (catch Exception _
              :write-failed)))))))

(defn- deliver-pending!
  "Deliver pending entries through the configured destination handler."
  [options settings]
  (when-not (valid-verification-time? (:verified-at options))
    (throw (ex-info "A valid verification timestamp is required"
                    {:reason :invalid-verification})))
  (let [handler (destination/destination-handler settings options)
        pending (vec (vals (:pending (store/read-state! (:state-file settings)))))
        outcomes (mapv (fn [document]
                         (try
                           (let [delivery (destination/upload! handler document)
                                 status (destination/delivery-status delivery)]
                             (case status
                               :uploaded (do
                                           (acknowledge-upload! (assoc options
                                                                       :fiscal-id (:fiscal-id document)
                                                                       :delivery (assoc delivery :document document)
                                                                       :verification-time!
                                                                       (or (:verification-time! options)
                                                                           #(str (java.time.OffsetDateTime/now))))
                                                                settings)
                                           {:status :delivered})
                               :browser-required (cond-> {:status :browser-required}
                                                   (:fallback delivery) (assoc :fallback true))
                               :ignored {:status :ignored}
                               {:status :needs-review}))
                           (catch Exception exception
                             (let [archived-document (get-in (store/read-state! (:state-file settings))
                                                             [:archived (:fiscal-id document)])]
                               (if (and (= (:sha256 document) (:sha256 archived-document))
                                        (= (:remote-path document) (:remote-path archived-document)))
                                 (try
                                   (when (:local-path document)
                                     (delete-archived-pdf! (:local-path document) (:sha256 document)))
                                   {:status :delivered}
                                   (catch Exception cleanup-exception
                                     {:status :delivered
                                      :cleanup-error {:reason (or (:reason (ex-data cleanup-exception)) :cleanup-failed)
                                                      :local-path (:local-path document)}}))
                                 (let [reason (or (:reason (ex-data exception)) :delivery-failed)]
                                   (cond
                                     (= :drive-cli-unavailable reason) {:status :browser-required
                                                                        :fallback true}
                                     (or (= :cleanup-failed reason)
                                         (:workspaces (ex-data exception)))
                                     {:status :needs-review
                                      :cleanup-error (assoc (select-keys (ex-data exception)
                                                                         [:workspaces :process-group])
                                                            :reason reason)}
                                     :else {:status :needs-review :reason reason})))))))
                       pending)
        plan-error (record-delivery-statuses! settings (map (fn [document outcome]
                                                              [(:fiscal-id document) (:status outcome)])
                                                            pending
                                                            outcomes))
        final-state (store/read-state! (:state-file settings))
        summary (cond-> {:delivered (count (filter #(= :delivered (:status %)) outcomes))
                         :browser-required (count (filter #(= :browser-required (:status %)) outcomes))
                         :pending (count (:pending final-state))
                         :archived (count (:archived final-state))}
                  plan-error
                  (assoc :plan-error plan-error)
                  (some :fallback outcomes)
                  (assoc :drive-cli-unavailable (count (filter :fallback outcomes)))
                  (some #(= :ignored (:status %)) outcomes)
                  (assoc :ignored (count (filter #(= :ignored (:status %)) outcomes)))
                  (some #(= :needs-review (:status %)) outcomes)
                  (assoc :needs-review (count (filter #(= :needs-review (:status %)) outcomes)))
                  (some :cleanup-error outcomes)
                  (assoc :cleanup-failed (count (filter :cleanup-error outcomes)))
                  (some :cleanup-error outcomes)
                  (assoc :cleanup-errors (vec (keep :cleanup-error outcomes))))]
    (println (pr-str (dissoc summary :cleanup-errors)))
    summary))

(defn main!
  "Run archive, destination delivery or verified acknowledgement."
  [{:keys [command] :as options}]
  (let [settings (or (:settings options) (load-settings! (or (:config options) "config.edn")))]
    (case command
      :archive (archive-mail! options settings)
      :deliver (deliver-pending! options settings)
      :ack (acknowledge-upload! options settings)
      (throw (ex-info "Unknown command. Use archive, deliver or ack." {:command command})))))
