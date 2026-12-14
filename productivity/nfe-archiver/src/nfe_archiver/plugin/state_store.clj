(ns nfe-archiver.plugin.state-store
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io])
  (:import [java.math BigInteger]
           [java.nio.file CopyOption Files StandardCopyOption]
           [java.security MessageDigest]))

(defn read-state!
  "Read archive state, returning empty outbox and archive maps when absent."
  [state-path]
  (if (.exists (io/file state-path))
    (edn/read-string (slurp state-path))
    {:pending {} :archived {}}))

(defn save-state!
  "Write archive state through an atomic sibling-file replacement."
  [state-path tempfile state]
  (let [target (.getAbsoluteFile (io/file state-path))
        temporary (.getAbsoluteFile (io/file tempfile))]
    (.mkdirs (.getParentFile target))
    (.mkdirs (.getParentFile temporary))
    (spit temporary (pr-str state))
    (try
      (Files/move (.toPath temporary) (.toPath target)
                  (into-array CopyOption [StandardCopyOption/REPLACE_EXISTING
                                          StandardCopyOption/ATOMIC_MOVE]))
      (catch java.nio.file.AtomicMoveNotSupportedException _
        (Files/move (.toPath temporary) (.toPath target)
                    (into-array CopyOption [StandardCopyOption/REPLACE_EXISTING]))))
    state))

(defn file-sha256!
  "Return the lowercase SHA-256 fingerprint of one local file."
  [file-path]
  (let [digest (MessageDigest/getInstance "SHA-256")]
    (format "%064x" (BigInteger. 1 (.digest digest (Files/readAllBytes (.toPath (io/file file-path))))))))
