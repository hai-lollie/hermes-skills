(ns shopping-protocol.plugin.ledger-store
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [shopping-protocol.logic.ledger :as ledger])
  (:import [java.nio.channels FileChannel]
           [java.nio.file CopyOption Files LinkOption StandardCopyOption StandardOpenOption]
           [java.nio.file.attribute FileAttribute PosixFilePermissions]))

(def ^:private writers-here (Object.))

(defn- private-folder!
  "Create the ledger's folder owner-only when missing; an existing folder is left as it is."
  [folder]
  (let [path (.toPath (io/file folder))]
    (when-not (Files/exists path (make-array LinkOption 0))
      (Files/createDirectories path (into-array FileAttribute [(PosixFilePermissions/asFileAttribute
                                                                (PosixFilePermissions/fromString "rwx------"))]))
      (Files/setPosixFilePermissions path (PosixFilePermissions/fromString "rwx------")))))

(defn- invalid-ledger
  "The refusal for a ledger file that is not a list of usable purchases."
  []
  (ex-info "The ledger file is not a list of purchases" {:reason :invalid-ledger}))

(defn- ledger-text!
  "Read the ledger file as EDN, turning reader errors into an invalid-ledger refusal."
  [ledger]
  (try (edn/read-string (slurp ledger))
       (catch RuntimeException _ (throw (invalid-ledger)))))

(defn entries!
  "Read the purchases recorded in the ledger file, checking each; a missing file holds none."
  [file]
  (let [ledger (io/file file)]
    (if-not (Files/exists (.toPath ledger) (make-array LinkOption 0))
      []
      (let [entries (ledger-text! ledger)]
        (when-not (and (vector? entries) (every? map? entries))
          (throw (invalid-ledger)))
        (try (mapv ledger/purchase-entry entries)
             (catch clojure.lang.ExceptionInfo _ (throw (invalid-ledger))))))))

(defn- owner-only-file
  "The attribute that creates a file readable and writable by its owner only."
  []
  (into-array FileAttribute [(PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))]))

(defn- lock-channel!
  "Open the ledger's sibling .lock file for writing, creating it owner-only when missing."
  [ledger]
  (FileChannel/open (.toPath (io/file (str (.getPath ledger) ".lock")))
                    #{StandardOpenOption/CREATE StandardOpenOption/WRITE}
                    (owner-only-file)))

(defn record!
  "Append one purchase under an exclusive lock via an owner-only temp file and atomic move."
  [file entry]
  (let [ledger (.getAbsoluteFile (io/file file))
        folder (.getParentFile ledger)]
    (private-folder! folder)
    (locking writers-here
      (with-open [channel (lock-channel! ledger)
                  _ (.lock channel)]
        (let [entries (conj (entries! ledger) entry)
              temporary (Files/createTempFile (.toPath folder) ".ledger" ".tmp" (owner-only-file))]
          (try
            (spit (.toFile temporary) (pr-str entries))
            (Files/move temporary (.toPath ledger)
                        (into-array CopyOption [StandardCopyOption/ATOMIC_MOVE StandardCopyOption/REPLACE_EXISTING]))
            (finally (Files/deleteIfExists temporary)))
          entries)))))
