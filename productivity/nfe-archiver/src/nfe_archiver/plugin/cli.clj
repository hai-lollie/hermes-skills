(ns nfe-archiver.plugin.cli
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.walk :as walk]
            [nfe-archiver.logic.archive :as archive]
            [nfe-archiver.logic.bill :as bill]
            [nfe-archiver.logic.fiscal-document :as fiscal-document]
            [nfe-archiver.logic.mail-message :as mail-message]
            [nfe-archiver.plugin.destination :as destination]
            [nfe-archiver.plugin.download :as download]
            [nfe-archiver.plugin.mail-reader :as mail-reader]
            [nfe-archiver.plugin.pdf :as pdf]
            [nfe-archiver.plugin.state-store :as store]
            [proton-drive.plugin.handler :as drive-handler])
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

(defn- read-document!
  "Read one opened PDF as an invoice or a bill, placed by its sender's rule."
  [settings message pdf-path]
  (let [text (pdf/read-pdf-text! pdf-path)
        rule (bill/sender-rule (:bills settings) (:from message))]
    (if-let [invoice (fiscal-document/read-fiscal-document
                      text (get-in settings [:classification :health-terms]))]
      (cond-> (mail-message/name-fiscal-document invoice message (:naming settings))
        rule (merge (bill/rule-placement rule)))
      (when-not (bill/excluded? text (:subject message)
                                (:bill-exclusions settings) (:subject-exclusions settings))
        (if-let [owed (when rule
                        (bill/read-bill text rule (:owner-tax-id settings) (:sent-at message)))]
          (cond-> owed
            (get-in settings [:mail :mark-read?])
            (assoc :remind? (not (bill/automatic-debit?
                                  (str (:subject message) ". " (mail-message/body-text message) ". " text)))))
          (when (bill/bill-like? text)
            :unclassified))))))

(defn- outbox-entry!
  "The pending entry for one named document."
  [handler named pdf-path]
  (merge (destination/upload-policy handler)
         (assoc (select-keys named [:fiscal-id :issuer-id :issued-on :recipient-id :category
                                    :friendly-name :remind?])
                :local-path pdf-path
                :remote-path (destination/remote-path handler named)
                :sha256 (store/file-sha256! pdf-path))))

(defn- archive-pdf!
  "Unlock and read one downloaded PDF: an outbox entry, or why it needs the operator."
  [settings handler message pdf-path]
  (let [sender (:from message)
        locked (pdf/locked? pdf-path)
        password (when locked
                   (bill/sender-rule (:pdf-passwords settings) sender))
        still-locked? (and locked (not (and password (pdf/unlock! pdf-path password))))
        never-filed? (and still-locked?
                          (bill/excluded? "" (:subject message)
                                          (:bill-exclusions settings) (:subject-exclusions settings)))
        operator-note {:message-id (:message-id message) :sender (:email sender)}
        document (when-not still-locked? (read-document! settings message pdf-path))]
    (cond
      never-filed? {:delete-path pdf-path}
      still-locked? {:locked operator-note :delete-path pdf-path}
      (= :unclassified document) {:unclassified operator-note :delete-path pdf-path}
      document {:entry (outbox-entry! handler document pdf-path)}
      :else {:delete-path pdf-path})))

(defn- archive-file-safely!
  "Isolate one unreadable or non-fiscal PDF from the rest of the sweep."
  [settings handler message pdf-path]
  (try
    (archive-pdf! settings handler message pdf-path)
    (catch Exception exception
      {:delete-path pdf-path
       :error {:message-id (:message-id message)
               :reason (or (:reason (ex-data exception)) :invalid-pdf)}})))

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
        read-ids (set (for [{:keys [entry message-id]} outcomes
                            :when (and (attached (:local-path entry))
                                       (not (bill/bill-id? (:fiscal-id entry))))]
                        message-id))
        covered? (comp read-ids :message-id :message)
        open (remove covered? collected-files)]
    {:challenges (vec (mapcat :challenges open))
     :errors (vec (mapcat :link-errors open))
     :covered (count (mapcat #(concat (:challenges %) (:link-errors %))
                             (filter covered? collected-files)))}))

(defn- changed-pdf!
  "True when the local file no longer holds the content it had."
  [local-path sha256]
  (not= sha256 (store/file-sha256! local-path)))

(defn- pending-copy!
  "How a new download relates to the pending PDF of the same fiscal ID."
  [state {:keys [fiscal-id local-path sha256]}]
  (let [{old-path :local-path old-sha256 :sha256} (get-in state [:pending fiscal-id])]
    (cond
      (not (and old-path (.exists (io/file old-path)))) :new
      (changed-pdf! old-path old-sha256) :changed
      (or (= old-sha256 sha256)
          (and (fiscal-document/same-printed-content? (pdf/read-pdf-text! old-path)
                                                      (pdf/read-pdf-text! local-path))
               (pdf/same-drawing! old-path local-path))) :same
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
                                          (update :superseded conj (assoc pending :message-id message-id)))
                (= :changed relation) (update :errors conj {:message-id message-id
                                                            :reason :changed-local-pdf}))))
          {:state state :revised 0 :superseded [] :errors []}
          (filter :entry outcomes)))

(defn- clean-superseded-files!
  "Delete downloads no longer pending; report, and keep, those edited since read."
  [downloads state]
  (let [active-paths (into #{} (map :local-path) (vals (:pending state)))]
    (into []
          (keep (fn [{:keys [local-path sha256 message-id]}]
                  (when (and (not (active-paths local-path)) (.exists (io/file local-path)))
                    (if (changed-pdf! local-path sha256)
                      {:message-id message-id :reason :changed-local-pdf}
                      (do (io/delete-file local-path true) nil)))))
          downloads)))

(defn- plan-notes!
  "Read what the current private plan still asks of the operator."
  [settings]
  (if (.exists (io/file (:plan-file settings)))
    (select-keys (edn/read-string (slurp (:plan-file settings))) [:challenges :locked :unclassified])
    {:challenges []}))

(defn- write-plan!
  "Write the current pending entries and what still needs the operator."
  [settings state notes]
  (store/save-state! (:plan-file settings)
                     (str (:plan-file settings) ".tmp")
                     (merge {:pending (vec (vals (:pending state)))}
                            (when-let [owed (seq (archive/reminders state))]
                              {:reminders (vec owed)})
                            notes)))

(defn- queue-saved-mail
  "When the owner opted in, queue the swept mail whose documents will be stored."
  [state settings collected-files outcomes {:keys [superseded troubled]}]
  (if (get-in settings [:mail :mark-read?])
    (let [swept (map :message collected-files)
          revised-ids (set (map :fiscal-id superseded))
          held (concat troubled
                       (filter (some-fn :locked :unclassified) outcomes)
                       (archive/unstored state (filter :entry outcomes) revised-ids))]
      (archive/queue-mail state swept (archive/saved-mail swept outcomes held) revised-ids))
    state))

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
        notes (reduce (fn [notes kind]
                        (if-let [found (seq (distinct (keep kind outcomes)))]
                          (assoc notes kind (vec found))
                          notes))
                      {:challenges challenges}
                      [:locked :unclassified])
        errors (into (:errors collected)
                     (concat (mapcat :errors collected-files) (:errors links) (keep :error outcomes)))]
    (doseq [pdf-path (keep :delete-path outcomes)]
      (io/delete-file pdf-path true))
    (let [recorded (store/with-state-lock!
                     (:state-file settings)
                     (fn []
                       (let [{:keys [state] :as recorded}
                             (record-entries! (store/read-state! (:state-file settings)) outcomes)
                             next-state (queue-saved-mail state settings collected-files outcomes
                                                          {:superseded (:superseded recorded)
                                                           :troubled (concat challenges errors (:errors recorded))})
                             downloads (concat (:superseded recorded)
                                               (for [{:keys [entry message-id]} outcomes
                                                     :when entry]
                                                 (assoc entry :message-id message-id)))]
                         (store/save-state! (:state-file settings) (:tempfile settings) next-state)
                         (let [edited (clean-superseded-files! downloads next-state)]
                           (write-plan! settings next-state notes)
                           (-> recorded
                               (assoc :state next-state)
                               (update :errors into edited))))))
          summary (cond-> {:pending (count (:pending (:state recorded)))
                           :challenges (count challenges)
                           :errors (into errors (:errors recorded))
                           :coverage (:coverage collected)}
                    (pos? (:revised recorded)) (assoc :revised (:revised recorded))
                    (pos? covered) (assoc :covered-links covered)
                    (:locked notes) (assoc :locked (count (:locked notes)))
                    (:unclassified notes) (assoc :unclassified (count (:unclassified notes))))]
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
                        (write-plan! settings next-state (plan-notes! settings))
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
            (write-plan! settings next-state (plan-notes! settings))
            nil
            (catch Exception _
              :write-failed)))))))

(defn- with-leftover
  "An outcome that also reports a private copy left behind without a scheduled retry."
  [outcome {:keys [leftover]}]
  (if (and leftover (not (:scheduled leftover)))
    (update outcome :cleanup-error #(-> (merge {:reason :copy-left-behind} %)
                                        (update :workspaces (fnil conj []) (:path leftover))))
    outcome))

(defn- acknowledge-delivery!
  "Archive one uploaded document; a failure still names a private copy left behind."
  [options settings document delivery]
  (try
    (acknowledge-upload! (assoc options
                                :fiscal-id (:fiscal-id document)
                                :delivery (assoc delivery :document document)
                                :verification-time! (or (:verification-time! options)
                                                        #(str (java.time.OffsetDateTime/now))))
                         settings)
    (catch Exception failure
      (throw (drive-handler/naming-leftover failure (:leftover delivery))))))

(defn- finish-archived!
  "Delete the local PDF of a document that is already archived; report when that fails."
  [document]
  (try
    (when (:local-path document)
      (delete-archived-pdf! (:local-path document) (:sha256 document)))
    {:status :delivered}
    (catch Exception failure
      {:status :delivered
       :cleanup-error {:reason (or (:reason (ex-data failure)) :cleanup-failed)
                       :local-path (:local-path document)}})))

(defn- undelivered
  "The outcome of a delivery that failed with the given data and archived nothing."
  [{:keys [reason workspaces] :as failure-data}]
  (cond
    (= :drive-cli-unavailable reason) {:status :browser-required :fallback true}
    (or (= :cleanup-failed reason) workspaces)
    {:status :needs-review
     :cleanup-error (assoc (select-keys failure-data [:workspaces :process-group])
                           :reason (or reason :delivery-failed))}
    :else {:status :needs-review}))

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
                             (with-leftover
                               (case status
                                 :uploaded (do
                                             (acknowledge-delivery! options settings document delivery)
                                             {:status :delivered})
                                 :browser-required (cond-> {:status :browser-required}
                                                     (:fallback delivery) (assoc :fallback true))
                                 :ignored {:status :ignored}
                                 {:status :needs-review})
                               delivery))
                           (catch Exception exception
                             (let [archived-document (get-in (store/read-state! (:state-file settings))
                                                             [:archived (:fiscal-id document)])]
                               (with-leftover
                                 (if (and (= (:sha256 document) (:sha256 archived-document))
                                          (= (:remote-path document) (:remote-path archived-document)))
                                   (finish-archived! document)
                                   (undelivered (ex-data exception)))
                                 (ex-data exception))))))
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

(defn- remind-recorded!
  "Record that one bill's reminder exists, so its mail can be marked."
  [{:keys [fiscal-id]} settings]
  (let [next-state (store/with-state-lock!
                     (:state-file settings)
                     (fn []
                       (let [next-state (archive/reminded (store/read-state! (:state-file settings)) fiscal-id)]
                         (store/save-state! (:state-file settings) (:tempfile settings) next-state)
                         (write-plan! settings next-state (plan-notes! settings))
                         next-state)))
        summary {:archived (count (:archived next-state))}]
    (println (pr-str summary))
    summary))

(defn- mark-saved-mail!
  "Flag delivered mail that owes no reminder; count it and the reminders owed."
  [options {:keys [state-file tempfile] :as settings}]
  (when (get-in settings [:mail :mark-read?])
    (let [state (store/read-state! state-file)
          mail-providers (delay (or (:mail-providers options)
                                    (mail-reader/configured-providers! (:mail settings))))
          attempts (mapv (fn [queued]
                           (try
                             (mail-reader/mark-read! @mail-providers queued)
                             {:marked (:message-id queued)}
                             (catch Exception _
                               {:failed (:message-id queued)})))
                         (archive/ready-mail state))
          marked (keep :marked attempts)
          counts (into {} (filter (comp pos? val))
                       {:marked-read (count marked)
                        :mark-read-failed (count (keep :failed attempts))
                        :to-remind (count (archive/reminders state))})]
      (when (seq marked)
        (store/with-state-lock!
          state-file
          #(store/save-state! state-file tempfile (archive/mail-marked (store/read-state! state-file) marked))))
      (when (seq counts)
        (println (pr-str counts)))
      counts)))

(defn- refuse-unnamed-mailboxes!
  "Refuse, before anything is saved, a command that needs mail when no mailbox is named."
  [{:keys [command mail-providers]} {:keys [mail]}]
  (when (and (or (= :archive command) (:mark-read? mail))
             (empty? (or mail-providers (:providers mail))))
    (throw (ex-info "Set :mail :providers to the email-reader providers to read, in config.local.edn"
                    {:reason :no-mail-providers :setting [:mail :providers]}))))

(defn main!
  "Run a command, then mark read whatever mail is now fully saved."
  [{:keys [command] :as options}]
  (let [settings (or (:settings options) (load-settings! (or (:config options) "config.edn")))
        command! (case command
                   :archive archive-mail!
                   :deliver deliver-pending!
                   :ack acknowledge-upload!
                   :reminded remind-recorded!
                   (throw (ex-info "Unknown command. Use archive, deliver, ack or reminded." {:command command})))]
    (refuse-unnamed-mailboxes! options settings)
    (let [summary (command! options settings)]
      (merge summary (mark-saved-mail! options settings)))))
