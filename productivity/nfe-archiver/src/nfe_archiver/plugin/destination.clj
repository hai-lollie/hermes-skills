(ns nfe-archiver.plugin.destination
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [nfe-archiver.logic.fiscal-document :as fiscal-document]
            [proton-drive.plugin.cli :as drive]
            [proton-drive.plugin.handler :as handler])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defprotocol Destination
  "Deliver and verify fiscal documents at one configured destination."
  (remote-path [handler document] "Return the destination-relative PDF path.")
  (upload-policy [handler] "Return duplicate-handling options for pending uploads.")
  (upload! [handler document] "Upload one pending document or request external delivery.")
  (verify! [handler evidence] "Verify one delivered document without assuming success."))

(defn delivery-status
  "Normalize a Proton action or status into a safe delivery status."
  [outcome]
  (let [status (or (:status outcome)
                   (case (:action outcome)
                     :browser-required :browser-required
                     :ignore (if (= :checksum-match (:reason outcome)) :uploaded :ignored)
                     :needs-review :needs-review
                     :store :uploaded
                     :needs-review))]
    (if (contains? #{:uploaded :browser-required :ignored :needs-review} status)
      status
      :needs-review)))

(defn- drive-request!
  "Run one Drive Handler command in the file's own folder, keeping paths off stdout."
  [{:keys [settings run-command!]} command file-path local-path]
  (let [folder-end (str/last-index-of file-path "/")]
    (binding [*out* (java.io.StringWriter.)]
      (drive/main! (cond-> {:command command
                            :settings (assoc settings :root (subs file-path 0 folder-end))
                            :remote-path (subs file-path (inc folder-end))
                            :local-path local-path}
                     run-command! (assoc :run-command! run-command!))))))

(defn- remove-verification-copy!
  "Delete the downloaded plaintext copy, refusing to continue if it stays behind."
  [directory copy]
  (try
    (Files/deleteIfExists (.toPath (io/file copy)))
    (Files/delete directory)
    (catch java.io.IOException exception
      (throw (ex-info "A verification copy could not be removed"
                      {:reason :cleanup-failed} exception)))))

(defn- remote-sha256!
  "Fingerprint the Drive copy through a private download; nil if unavailable."
  [{{:keys [runtime-dir]} :settings :as proton-drive} file-path]
  (let [no-attributes (make-array FileAttribute 0)
        parent (Files/createDirectories (.toPath (io/file runtime-dir)) no-attributes)
        directory (Files/createTempDirectory parent "verify" no-attributes)
        copy (io/file (str directory) "copy.pdf")]
    (try
      (let [{:keys [action sha256]} (drive-request! proton-drive :download file-path (str copy))]
        (when (= :browser-required action)
          (throw (ex-info "The Drive CLI became unavailable before the checksum download"
                          {:reason :drive-cli-unavailable})))
        sha256)
      (finally
        (remove-verification-copy! directory copy)))))

(defn- drive-upload!
  "Upload through the Drive Handler; an identical existing file counts as uploaded."
  [proton-drive {:keys [local-path sha256 override] file-path :remote-path}]
  (let [queued (assoc-in proton-drive [:settings :override] (true? override))
        outcome (drive-request! queued :upload file-path local-path)]
    (if (and (= :override-disabled (:reason outcome))
             (= sha256 (try
                         (remote-sha256! proton-drive file-path)
                         (catch Exception failure
                           (throw (handler/naming-leftover failure (:leftover outcome)))))))
      (assoc outcome :reason :checksum-match)
      outcome)))

(defn- confirmed-by-operator
  "Verify only on an explicit destination confirmation."
  [{:keys [destination-confirmed size]}]
  {:verified (true? destination-confirmed)
   :size size})

(defn- drive-verify!
  "Check a CLI delivery by checksum; a manual acknowledgement needs confirmation."
  [proton-drive {:keys [delivery document] :as evidence}]
  (if delivery
    {:verified (= (:sha256 document) (remote-sha256! proton-drive (:remote-path document)))}
    (confirmed-by-operator evidence)))

(defn- proton-upload!
  "Upload one document and attach its delivery status."
  [upload-fn document]
  (let [outcome (upload-fn document)]
    (assoc outcome :status (delivery-status outcome))))

(defrecord ProtonDriveDestination [root upload-fn verify-fn override]
  Destination
  (remote-path [_ document]
    (fiscal-document/archive-path root document))
  (upload-policy [_]
    {:override override})
  (upload! [_ document]
    (proton-upload! upload-fn document))
  (verify! [_ evidence]
    (verify-fn evidence)))

(defrecord InjectedDestination [root upload-fn verify-fn]
  Destination
  (remote-path [_ document]
    (fiscal-document/archive-path root document))
  (upload-policy [_]
    {:override false})
  (upload! [_ document]
    (when-not upload-fn
      (throw (ex-info "An injected destination requires upload-fn" {:reason :missing-upload})))
    (upload-fn document))
  (verify! [_ evidence]
    (when-not verify-fn
      (throw (ex-info "An injected destination requires verify-fn" {:reason :missing-verification})))
    (verify-fn evidence)))

(defn- proton-destination
  "Proton Drive through the Drive Handler, unless the caller injects its own effects."
  [{:keys [destination runtime-dir]} options]
  (let [{:keys [root override] :or {override false}} destination
        proton-drive {:settings (assoc (select-keys destination [:effects-provider :drive-cli :sign-in :cleanup-retry])
                                       :override override
                                       :runtime-dir (str runtime-dir "/proton-drive"))
                      :run-command! (:run-command! options)}]
    (->ProtonDriveDestination
     root
     (or (:upload! options) (partial drive-upload! proton-drive))
     (or (:verify! options)
         (if (:upload! options) confirmed-by-operator (partial drive-verify! proton-drive)))
     override)))

(defn destination-handler
  "Choose Proton Drive by default or return an injected destination."
  [settings options]
  (or (:destination-handler options)
      (let [{:keys [type root] :or {type :proton-drive}} (:destination settings)]
        (case type
          :proton-drive (proton-destination settings options)
          :injected (->InjectedDestination root (:upload! options) (:verify! options))
          (throw (ex-info "Unknown fiscal destination" {:reason :unknown-destination}))))))
