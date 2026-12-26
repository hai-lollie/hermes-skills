(ns shopping-protocol.plugin.ledger-store
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io])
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

(defn entries!
  "Read the purchases recorded in the ledger file; a missing file holds none."
  [file]
  (let [ledger (io/file file)]
    (if-not (Files/exists (.toPath ledger) (make-array LinkOption 0))
      []
      (let [entries (edn/read-string (slurp ledger))]
        (when-not (and (vector? entries) (every? map? entries))
          (throw (ex-info "The ledger file is not a list of purchases" {:reason :invalid-ledger})))
        entries))))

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
