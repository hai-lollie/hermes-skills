(ns nfe-archiver.plugin.state-store
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io])
  (:import [java.math BigInteger]
           [java.nio.channels FileChannel]
           [java.nio.file CopyOption Files OpenOption StandardCopyOption StandardOpenOption]
           [java.security MessageDigest]))

(defn read-state!
  "Read archive state, returning empty outbox and archive maps when absent."
  [state-path]
  (if (.exists (io/file state-path))
    (edn/read-string (slurp state-path))
    {:pending {} :archived {}}))

(def ^:private state-lock
  "Serialize archive state transitions inside this JVM."
  (Object.))

(defn with-state-lock!
  "Run one critical section while holding the archive's interprocess lock."
  [state-path critical-section]
  (locking state-lock
    (let [lock-file (.getAbsoluteFile (io/file (str state-path ".lock")))]
      (.mkdirs (.getParentFile lock-file))
      (with-open [channel (FileChannel/open (.toPath lock-file)
                                            (into-array OpenOption [StandardOpenOption/CREATE
                                                                    StandardOpenOption/WRITE]))]
        (let [lock (.lock channel)]
          (try
            (critical-section)
            (finally (.release lock))))))))

(defn save-state!
  "Write archive state through a unique atomic sibling-file replacement."
  [state-path tempfile state]
  (let [target (.getAbsoluteFile (io/file state-path))
        parent (.toPath (.getParentFile target))]
    (Files/createDirectories parent (make-array java.nio.file.attribute.FileAttribute 0))
    (let [temporary (Files/createTempFile parent (.getName (io/file tempfile)) ".tmp"
                                          (make-array java.nio.file.attribute.FileAttribute 0))]
      (try
        (Files/setPosixFilePermissions
         temporary
         (java.nio.file.attribute.PosixFilePermissions/fromString "rw-------"))
        (spit (.toFile temporary) (pr-str state))
        (with-open [channel (FileChannel/open temporary
                                              (into-array OpenOption [StandardOpenOption/WRITE]))]
          (.force channel true))
        (try
          (Files/move temporary (.toPath target)
                      (into-array CopyOption [StandardCopyOption/REPLACE_EXISTING
                                              StandardCopyOption/ATOMIC_MOVE]))
          (catch java.nio.file.AtomicMoveNotSupportedException _
            (Files/move temporary (.toPath target)
                        (into-array CopyOption [StandardCopyOption/REPLACE_EXISTING]))))
        (with-open [directory (FileChannel/open parent
                                                (into-array OpenOption [StandardOpenOption/READ]))]
          (.force directory true))
        (finally (Files/deleteIfExists temporary))))
    state))

(defn file-sha256!
  "Return the lowercase SHA-256 fingerprint of one local file."
  [file-path]
  (let [digest (MessageDigest/getInstance "SHA-256")]
    (format "%064x" (BigInteger. 1 (.digest digest (Files/readAllBytes (.toPath (io/file file-path))))))))
