(ns newsletter-unsubscribe.plugin.campaign-store
  (:require [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io])
  (:import [java.nio ByteBuffer]
           [java.nio.channels FileChannel]
           [java.nio.charset StandardCharsets]
           [java.nio.file AtomicMoveNotSupportedException CopyOption Files OpenOption StandardCopyOption StandardOpenOption]
           [java.nio.file.attribute FileAttribute PosixFilePermissions]
           [java.security MessageDigest]))

(defn- owner-only!
  "Restrict one runtime path to its owner on a POSIX filesystem."
  [path directory?]
  (Files/setPosixFilePermissions (.toPath (io/file path))
                                 (PosixFilePermissions/fromString
                                  (if directory? "rwx------" "rw-------"))))

(declare sync-directory! write-fully! atomic-move!)

(defn- journal-name
  "Derive a stable journal filename for one absolute directory path."
  [directory]
  (let [digest (.digest (MessageDigest/getInstance "SHA-256")
                        (.getBytes (.getAbsolutePath directory) StandardCharsets/UTF_8))]
    (str ".newsletter-init-" (apply str (map #(format "%02x" %) digest)) ".edn")))

(defn- pending-journal!
  "Find a durable initialization journal in the directory's ancestors."
  [directory]
  (let [filename (journal-name directory)
        absolute-path (.getAbsolutePath directory)]
    (some (fn [ancestor]
            (let [journal (io/file ancestor filename)]
              (try
                (let [pending (edn/read-string (slurp journal))]
                  (when (= absolute-path (:directory pending))
                    {:journal journal
                     :directories (mapv io/file (:directories pending))}))
                (catch java.io.FileNotFoundException _ nil))))
          (take-while some? (iterate #(.getParentFile %) directory)))))

(defn- write-pending-journal!
  "Publish a complete journal atomically, then fsync its parent directory."
  [journal directory directories]
  (let [pending {:directory (.getAbsolutePath directory)
                 :directories (mapv #(.getAbsolutePath %) directories)}
        parent (.toPath (.getParentFile journal))
        temporary (Files/createTempFile parent ".newsletter-init-" ".tmp" (make-array FileAttribute 0))]
    (try
      (owner-only! (.toFile temporary) false)
      (with-open [channel (FileChannel/open temporary (into-array OpenOption [StandardOpenOption/WRITE]))]
        (let [buffer (ByteBuffer/wrap (.getBytes (pr-str pending) StandardCharsets/UTF_8))]
          (write-fully! (fn [_] (.write channel buffer)) buffer))
        (.force channel true))
      (try
        (atomic-move! temporary (.toPath journal))
        (catch AtomicMoveNotSupportedException exception
          (throw (ex-info "Atomic journal publication is unavailable"
                          {:journal (str journal)} exception))))
      (sync-directory! parent)
      journal
      (finally
        (Files/deleteIfExists temporary)))))

(defn- ensure-directory!
  "Create directories and durably retry every unfinished parent sync."
  [path]
  (let [directory (.getAbsoluteFile (io/file path))
        ancestors (take-while some? (iterate #(.getParentFile %) directory))
        new-directories (->> ancestors (remove #(.exists %)) reverse vec)
        existing-root (some #(when (.exists %) %) ancestors)
        pending (or (pending-journal! directory)
                    (when (seq new-directories)
                      {:journal (io/file existing-root (journal-name directory))
                       :directories new-directories}))]
    (when pending
      (when-not (.exists (:journal pending))
        (write-pending-journal! (:journal pending) directory (:directories pending)))
      (Files/createDirectories (.toPath directory) (make-array FileAttribute 0))
      (doseq [pending-directory (:directories pending)]
        (owner-only! pending-directory true)
        (sync-directory! (.toPath (.getParentFile pending-directory))))
      (Files/deleteIfExists (.toPath (:journal pending)))
      (sync-directory! (.toPath (.getParentFile (:journal pending)))))
    (owner-only! directory true)
    (:directories pending)))

(defn read-edn!
  "Read one EDN file, returning an empty map when it is absent."
  [path]
  (if (.exists (io/file path))
    (edn/read-string (slurp path))
    {}))

(defn read-state!
  "Read durable newsletter campaign state from disk."
  [path]
  (read-edn! path))

(defn- atomic-move!
  "Atomically replace a state file without a non-atomic fallback."
  [temporary target]
  (Files/move temporary target
              (into-array CopyOption [StandardCopyOption/REPLACE_EXISTING
                                      StandardCopyOption/ATOMIC_MOVE])))

(defn- sync-directory!
  "Fsync a directory after its state entry changes."
  [directory]
  (with-open [channel (FileChannel/open directory (into-array OpenOption [StandardOpenOption/READ]))]
    (.force channel true)))

(defn write-fully!
  "Write every buffer byte or fail when the channel stops progressing."
  [write! buffer]
  (while (.hasRemaining buffer)
    (let [written (write! buffer)]
      (when-not (pos? written)
        (throw (ex-info "State channel did not accept bytes" {:remaining (.remaining buffer)}))))))

(defn save-state!
  "Write and fsync a unique tempfile, then atomically replace state."
  [path state]
  (let [target (.getAbsoluteFile (io/file path))
        parent (.toPath (.getParentFile target))]
    (ensure-directory! (.toFile parent))
    (let [temporary (Files/createTempFile parent ".campaigns-" ".tmp" (make-array FileAttribute 0))]
      (try
        (with-open [channel (FileChannel/open temporary (into-array OpenOption [StandardOpenOption/WRITE]))]
          (let [buffer (ByteBuffer/wrap (.getBytes (pr-str state) StandardCharsets/UTF_8))]
            (write-fully! (fn [_] (.write channel buffer)) buffer))
          (.force channel true))
        (owner-only! (.toFile temporary) false)
        (try
          (atomic-move! temporary (.toPath target))
          (catch AtomicMoveNotSupportedException exception
            (throw (ex-info "Atomic state replacement is unavailable"
                            {:state-file (str target)} exception))))
        (sync-directory! parent)
        state
        (finally
          (Files/deleteIfExists temporary))))))

(def ^:private jvm-state-lock
  "Monitor that serializes state transactions inside this JVM."
  (Object.))

(defn with-state-lock!
  "Serialize a complete state transaction within and across processes."
  [path operation!]
  (let [target (.getAbsoluteFile (io/file path))
        lock-file (io/file (str (.getAbsolutePath target) ".lock"))]
    (ensure-directory! (.getParentFile target))
    (locking jvm-state-lock
      (with-open [channel (FileChannel/open (.toPath lock-file)
                                            (into-array OpenOption [StandardOpenOption/CREATE
                                                                    StandardOpenOption/WRITE]))]
        (owner-only! lock-file false)
        (let [file-lock (.lock channel)]
          (try
            (operation!)
            (finally
              (.release file-lock))))))))

(defn read-messages!
  "Read normalized JSON messages in deterministic filename order."
  [messages-directory]
  (let [directory (io/file messages-directory)]
    (if (.exists directory)
      (mapv (fn [message-file]
              (json/read-str (slurp message-file) :key-fn keyword))
            (sort-by #(.getName %)
                     (filter #(and (.isFile %) (.endsWith (.getName %) ".json"))
                             (.listFiles directory))))
      [])))

(declare delete-messages!)

(defn write-messages!
  "Replace transient mail with deterministic owner-only JSON files."
  [messages-directory messages]
  (ensure-directory! messages-directory)
  (delete-messages! messages-directory)
  (mapv (fn [index message]
          (let [message-file (io/file messages-directory (format "%06d.json" index))]
            (spit message-file (json/write-str message))
            (owner-only! message-file false)
            message-file))
        (range)
        messages))

(defn delete-messages!
  "Delete only temporary JSON messages from the runtime directory."
  [messages-directory]
  (doseq [message-file (.listFiles (io/file messages-directory))
          :when (and (.isFile message-file) (.endsWith (.getName message-file) ".json"))]
    (io/delete-file message-file)))
