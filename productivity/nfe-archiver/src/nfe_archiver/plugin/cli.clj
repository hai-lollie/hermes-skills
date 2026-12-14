(ns nfe-archiver.plugin.cli
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.walk :as walk]
            [nfe-archiver.logic.archive :as archive]
            [nfe-archiver.logic.fiscal-document :as fiscal-document]
            [nfe-archiver.logic.mail-message :as mail-message]
            [nfe-archiver.plugin.download :as download]
            [nfe-archiver.plugin.himalaya :as himalaya]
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

(defn- load-settings!
  "Load public settings and an optional config.local.edn override."
  [config-path]
  (let [config-file (io/file config-path)
        local-file (io/file (.getParentFile config-file) "config.local.edn")
        public-settings (edn/read-string (slurp config-file))
        local-settings (when (.exists local-file) (edn/read-string (slurp local-file)))]
    (expand-runtime-paths (merge public-settings local-settings))))

(defn- message-directory
  "Return a stable private runtime directory for one message."
  [settings message]
  (let [seed (.getBytes (:message-id message) StandardCharsets/UTF_8)]
    (str (:runtime-dir settings) "/downloads/" (UUID/nameUUIDFromBytes seed))))

(defn- pdf-attachments
  "Select only attached PDF parts from one message."
  [message]
  (filter #(and (= "attachment" (:role %)) (= "application/pdf" (:mime %))) (:parts message)))

(defn- attachment-files!
  "Download attached PDFs into the message's private runtime directory."
  [provider settings message]
  (mapv (fn [attachment]
          (let [destination (str (message-directory settings message) "/attachment-" (:id attachment) ".pdf")]
            (:path (download/save-pdf! destination ((:attachment-bytes! provider) message attachment)))))
        (pdf-attachments message)))

(defn- link-files!
  "Download direct-link PDFs and keep unsupported challenges separate."
  [settings message]
  (let [attempts (map-indexed
                  (fn [index link]
                    (try
                      {:path (:path (download/download-pdf!
                                     link
                                     (str (message-directory settings message) "/link-" index ".pdf")))}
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
  [settings message pdf-path]
  (when-let [document (fiscal-document/read-fiscal-document (pdf/read-pdf-text! pdf-path))]
    (let [named (mail-message/name-fiscal-document document message (:naming settings))]
      (assoc (select-keys named [:fiscal-id :issuer-id :issued-on :service-on :recipient-id
                                 :category :friendly-name])
             :local-path pdf-path
             :remote-path (fiscal-document/archive-path (:archive-root settings) named)
             :sha256 (store/file-sha256! pdf-path)))))

(defn- message-files!
  "Collect attached and direct-link PDFs for one message."
  [provider settings message]
  (let [links (link-files! settings message)]
    (assoc links
           :message message
           :paths (into (attachment-files! provider settings message) (:paths links)))))

(defn- clean-superseded-files!
  "Delete duplicate downloads that are no longer pending uploads."
  [entries state]
  (let [active-paths (into #{} (map :local-path) (vals (:pending state)))]
    (doseq [pdf-path (set (map :local-path entries))
            :when (not (contains? active-paths pdf-path))]
      (io/delete-file pdf-path true))))

(defn- archive-mail!
  "Collect fiscal PDFs and persist the pending browser-upload plan."
  [options settings]
  (let [provider (or (:provider options)
                     (himalaya/himalaya-provider! (get-in settings [:mail :account])
                                                  (get-in settings [:mail :mailbox])))
        collected (himalaya/collect-candidates! provider (get-in settings [:mail :queries]))
        collected-files (mapv #(message-files! provider settings %) (:messages collected))
        entries (vec (mapcat (fn [{:keys [message paths]}]
                               (keep #(archive-pdf! settings message %) paths))
                             collected-files))
        previous-state (store/read-state! (:state-file settings))
        state (reduce archive/record-document previous-state entries)
        challenges (vec (mapcat :challenges collected-files))
        errors (into (:errors collected) (mapcat :errors collected-files))]
    (store/save-state! (:state-file settings) (:tempfile settings) state)
    (clean-superseded-files! entries state)
    (spit (:plan-file settings) (pr-str {:pending (vec (vals (:pending state)))
                                         :challenges challenges}))
    (let [summary {:pending (count (:pending state))
                   :challenges (count challenges)
                   :errors errors}]
      (println (pr-str summary))
      summary)))

(defn- acknowledge-upload!
  "Archive one verified upload and remove its local PDF."
  [options settings]
  (let [state (store/read-state! (:state-file settings))
        fiscal-id (:fiscal-id options)
        local-path (get-in state [:pending fiscal-id :local-path])
        verification (cond-> {:verified-at (:verified-at options)}
                       (:size options) (assoc :size (:size options)))
        next-state (archive/acknowledge-document state fiscal-id verification)]
    (store/save-state! (:state-file settings) (:tempfile settings) next-state)
    (when local-path (io/delete-file local-path true))
    (let [summary {:pending (count (:pending next-state))
                   :archived (count (:archived next-state))}]
      (println (pr-str summary))
      summary)))

(defn main!
  "Run the archive or verified-acknowledgement command."
  [{:keys [command] :as options}]
  (let [settings (or (:settings options) (load-settings! (or (:config options) "config.edn")))]
    (case command
      :archive (archive-mail! options settings)
      :ack (acknowledge-upload! options settings)
      (throw (ex-info "Unknown command. Use archive or ack." {:command command})))))
