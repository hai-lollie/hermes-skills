(ns shopping-protocol.plugin.ledger-store
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [shopping-protocol.logic.ledger :as ledger])
  (:import [java.io IOException]
           [java.nio.channels FileChannel OverlappingFileLockException]
           [java.nio.charset StandardCharsets]
           [java.nio.file AccessDeniedException CopyOption Files LinkOption NoSuchFileException OpenOption
            StandardCopyOption StandardOpenOption]
           [java.nio.file.attribute BasicFileAttributes FileAttribute PosixFilePermissions]
           [java.util.concurrent TimeUnit]
           [java.util.concurrent.locks ReentrantLock]))

(def ^:private ^ReentrantLock writers-here (ReentrantLock.))

(def ^:private max-ledger-bytes (* 5 1024 1024))

(def ^:private default-wait-ms 10000)

(def ^:private retry-ms 100)

(def ^:private no-follow (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))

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

(defn- not-a-file
  "The refusal for a ledger or lock path that is a link, folder, device or pipe."
  []
  (ex-info "The ledger path is not a regular file" {:reason :ledger-not-a-file}))

(defn- access-denied
  "The refusal for a ledger, lock or folder the user's file permissions do not let us use."
  []
  (ex-info "The ledger, its lock or its folder may not be opened" {:reason :ledger-access-denied}))

(defn- path-kind!
  "Whether a path is missing, a regular file or else, not following links; else denied."
  [path]
  (try (if (.isRegularFile (Files/readAttributes path BasicFileAttributes no-follow)) :file :other)
       (catch NoSuchFileException _ :missing)
       (catch IOException _ (throw (access-denied)))))

(defn- ledger-text!
  "Read the ledger as EDN up to its size limit; anything unreadable is an invalid ledger."
  [path]
  (try
    (with-open [stream (Files/newInputStream path (into-array OpenOption [LinkOption/NOFOLLOW_LINKS]))]
      (let [content (.readNBytes stream (inc max-ledger-bytes))]
        (when (< max-ledger-bytes (alength content))
          (throw (invalid-ledger)))
        (edn/read-string (String. content StandardCharsets/UTF_8))))
    (catch AccessDeniedException _ (throw (access-denied)))
    (catch Throwable _ (throw (invalid-ledger)))))

(defn entries!
  "Read and check the ledger file's lines and purchase ids; a missing file holds none."
  [file]
  (let [path (.toPath (io/file file))]
    (case (path-kind! path)
      :missing []
      :other (throw (not-a-file))
      (let [entries (ledger-text! path)]
        (when-not (and (vector? entries) (every? map? entries))
          (throw (invalid-ledger)))
        (try (ledger/stored-entries entries)
             (catch clojure.lang.ExceptionInfo _ (throw (invalid-ledger))))))))

(defn- owner-only-file
  "The attribute that creates a file readable and writable by its owner only."
  []
  (into-array FileAttribute [(PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))]))

(defn- lock-channel!
  "Open the ledger's sibling .lock file for writing, owner-only and never through a link."
  [ledger]
  (let [path (.toPath (io/file (str (.getPath ledger) ".lock")))]
    (when (= :other (path-kind! path))
      (throw (not-a-file)))
    (FileChannel/open path #{StandardOpenOption/CREATE StandardOpenOption/WRITE LinkOption/NOFOLLOW_LINKS}
                      (owner-only-file))))

(defn- busy
  "The refusal for a ledger another change keeps locked past the wait."
  []
  (ex-info "Another purchase is being recorded" {:reason :ledger-busy}))

(defn- exclusive-lock!
  "Take the channel's exclusive lock, retrying every 100 ms until the deadline, else busy."
  [^FileChannel channel deadline]
  (loop []
    (or (try (.tryLock channel) (catch OverlappingFileLockException _ nil))
        (if (< (System/nanoTime) deadline)
          (do (Thread/sleep (long retry-ms)) (recur))
          (throw (busy))))))

(defn- ledger-bytes
  "The entries as UTF-8 EDN, refused when they would pass the size the ledger is read up to."
  [entries]
  (let [content (.getBytes ^String (pr-str entries) StandardCharsets/UTF_8)]
    (when (< max-ledger-bytes (alength content))
      (throw (ex-info "The ledger would grow past its size limit" {:reason :ledger-too-large})))
    content))

(defn- replace-ledger!
  "Write entries to an owner-only temp file and move it over the ledger atomically."
  [folder ledger entries]
  (let [content (ledger-bytes entries)
        temporary (Files/createTempFile (.toPath folder) ".ledger" ".tmp" (owner-only-file))]
    (try
      (Files/write temporary ^bytes content (into-array OpenOption []))
      (Files/move temporary (.toPath ledger)
                  (into-array CopyOption [StandardCopyOption/ATOMIC_MOVE StandardCopyOption/REPLACE_EXISTING]))
      (finally (Files/deleteIfExists temporary)))))

(defn change!
  "Apply a pure ledger change under an exclusive lock; write the entries it returns, if any."
  ([file change] (change! file change {}))
  ([file change {:keys [wait-ms] :or {wait-ms default-wait-ms}}]
   (let [ledger (.getAbsoluteFile (io/file file))
         folder (.getParentFile ledger)
         deadline (+ (System/nanoTime) (* wait-ms 1000000))]
     (try
       (private-folder! folder)
       (when-not (.tryLock writers-here (long wait-ms) TimeUnit/MILLISECONDS)
         (throw (busy)))
       (try
         (with-open [channel (lock-channel! ledger)
                     _ (exclusive-lock! channel deadline)]
           (let [{:keys [outcome entries]} (change (entries! ledger))]
             (when entries
               (replace-ledger! folder ledger entries))
             outcome))
         (finally (.unlock writers-here)))
       (catch AccessDeniedException _ (throw (access-denied)))))))
