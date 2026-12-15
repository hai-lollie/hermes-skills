(ns proton-drive.plugin.handler
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [proton-drive.logic.paths :as paths]
            [proton-drive.logic.upload-policy :as upload-policy])
  (:import [java.math BigInteger]
           [java.security MessageDigest]))

(defprotocol DriveHandler
  "Manage files at one Proton Drive destination."
  (list-files! [handler relative-path] "List metadata for files in one folder.")
  (ensure-folder! [handler relative-path] "Create a folder path when it is absent.")
  (file-metadata! [handler relative-path] "Read existence, size and checksum metadata.")
  (upload-file! [handler local-path relative-path] "Store or ignore one local file by policy.")
  (download-file! [handler relative-path local-path] "Download and fingerprint one remote file.")
  (read-pdf-text! [handler local-path] "Extract text from one local PDF."))

(defn file-sha256!
  "Return the lowercase SHA-256 fingerprint of one local file."
  [file-path]
  (let [digest (MessageDigest/getInstance "SHA-256")]
    (with-open [input (io/input-stream file-path)]
      (let [buffer (byte-array 8192)]
        (loop [read-count (.read input buffer)]
          (when (pos? read-count)
            (.update digest buffer 0 read-count)
            (recur (.read input buffer))))))
    (format "%064x" (BigInteger. 1 (.digest digest)))))

(defn- browser-upload!
  "Apply the duplicate policy and invoke an injected storage effect."
  [root override effects local-path relative-path]
  (let [remote-path (paths/join-path root relative-path)
        folder-path (str/join "/" (remove str/blank? [root (.getParent (io/file relative-path))]))
        local-sha256 (file-sha256! local-path)]
    (if-not (:remote-metadata! effects)
      {:action :browser-required
       :local-path local-path
       :remote-path remote-path
       :local-sha256 local-sha256
       :override override}
      (let [remote-metadata ((:remote-metadata! effects) remote-path)
            decision (upload-policy/upload-decision
                      (assoc remote-metadata
                             :remote-exists? (:exists? remote-metadata)
                             :override override
                             :local-sha256 local-sha256
                             :remote-sha256 (:sha256 remote-metadata)))]
        (if (= :store (:action decision))
          (if-let [store! (:store! effects)]
            (do
              (when-let [ensure-folders! (:ensure-folders! effects)]
                (ensure-folders! folder-path))
              (assoc decision :local-sha256 local-sha256 :stored (store! local-path remote-path)))
            {:action :browser-required
             :local-path local-path
             :remote-path remote-path
             :local-sha256 local-sha256
             :override override})
          (assoc decision :local-sha256 local-sha256))))))

(defrecord ProtonDriveHandler [root override effects]
  DriveHandler
  (list-files! [_ relative-path]
    (if-let [list-files-effect! (:list-files! effects)]
      (list-files-effect! (paths/join-path root relative-path))
      {:action :browser-required :operation :list
       :path (paths/join-path root relative-path)}))
  (ensure-folder! [_ relative-path]
    (if-let [ensure-folders-effect! (:ensure-folders! effects)]
      (ensure-folders-effect! (paths/join-path root relative-path))
      {:action :browser-required :operation :ensure-folder
       :path (paths/join-path root relative-path)}))
  (file-metadata! [_ relative-path]
    (if-let [metadata-effect! (:remote-metadata! effects)]
      (metadata-effect! (paths/join-path root relative-path))
      {:action :browser-required :operation :metadata
       :path (paths/join-path root relative-path)}))
  (upload-file! [_ local-path relative-path]
    (browser-upload! root override effects local-path relative-path))
  (download-file! [_ relative-path local-path]
    (if-let [download-effect! (:download! effects)]
      (do
        (download-effect! (paths/join-path root relative-path) local-path)
        {:local-path local-path :sha256 (file-sha256! local-path)})
      {:action :browser-required :operation :download
       :remote-path (paths/join-path root relative-path)
       :local-path local-path}))
  (read-pdf-text! [_ local-path]
    (with-open [document (org.apache.pdfbox.Loader/loadPDF (io/file local-path))]
      (str/trim (.getText (org.apache.pdfbox.text.PDFTextStripper.) document)))))

(defn handler
  "Build a Proton Drive handler for a configured root folder with injected effects."
  [{:keys [root override] :or {override false}} effects]
  (when (str/blank? root)
    (throw (ex-info "Set :root in config.local.edn to the Proton Drive folder to use" {:reason :missing-root})))
  (->ProtonDriveHandler root override (or effects {})))
