(ns shopping-protocol.plugin.ledger-store
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [shopping-protocol.logic.ledger :as ledger])
  (:import [java.nio.file CopyOption Files LinkOption StandardCopyOption]
           [java.nio.file.attribute FileAttribute PosixFilePermissions]))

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

(defn record!
  "Append one purchase to the ledger via an owner-only temp file and an atomic move."
  [file entry]
  (let [ledger (io/file file)
        folder (.getAbsoluteFile (.getParentFile (.getAbsoluteFile ledger)))
        _ (private-folder! folder)
        entries (conj (entries! file) entry)
        temporary (Files/createTempFile (.toPath folder) ".ledger" ".tmp"
                                        (into-array FileAttribute [(PosixFilePermissions/asFileAttribute
                                                                    (PosixFilePermissions/fromString "rw-------"))]))]
    (try
      (spit (.toFile temporary) (pr-str entries))
      (Files/move temporary (.toPath ledger)
                  (into-array CopyOption [StandardCopyOption/ATOMIC_MOVE StandardCopyOption/REPLACE_EXISTING]))
      (finally (Files/deleteIfExists temporary)))
    entries))
