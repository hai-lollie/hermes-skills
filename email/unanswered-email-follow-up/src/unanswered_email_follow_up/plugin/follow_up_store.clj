(ns unanswered-email-follow-up.plugin.follow-up-store
  (:require [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io])
  (:import [java.nio ByteBuffer]
           [java.nio.channels FileChannel]
           [java.nio.charset StandardCharsets]
           [java.nio.file AtomicMoveNotSupportedException CopyOption Files OpenOption StandardCopyOption StandardOpenOption]
           [java.nio.file.attribute FileAttribute PosixFilePermissions]))

(defn- owner-only!
  "Restrict one runtime path to its owner on a POSIX filesystem."
  [path directory?]
  (Files/setPosixFilePermissions (.toPath (io/file path))
                                 (PosixFilePermissions/fromString
                                  (if directory? "rwx------" "rw-------"))))

(declare sync-directory!)

(defn- ensure-directory!
  "Create directories, secure them, and sync each new directory's parent."
  [path]
  (let [directory (.getAbsoluteFile (io/file path))
        new-directories (->> (iterate #(.getParentFile %) directory)
                             (take-while #(and % (not (.exists %))))
                             reverse
                             vec)]
    (Files/createDirectories (.toPath directory) (make-array FileAttribute 0))
    (doseq [new-directory new-directories]
      (owner-only! new-directory true)
      (sync-directory! (.toPath (.getParentFile new-directory))))
    (owner-only! directory true)
    new-directories))

(defn read-edn!
  "Read one EDN file, returning an empty map when it is absent."
  [path]
  (if (.exists (io/file path))
    (edn/read-string (slurp path))
    {}))

(defn read-state!
  "Read durable follow-up report state from disk."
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
    (let [temporary (Files/createTempFile parent ".follow-ups-" ".tmp" (make-array FileAttribute 0))]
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
  "Read normalized JSON messages and restore direction keywords."
  [messages-directory]
  (let [directory (io/file messages-directory)]
    (if (.exists directory)
      (mapv (fn [message-file]
              (let [message (json/read-str (slurp message-file) :key-fn keyword)]
                (cond-> message
                  (string? (:direction message)) (update :direction keyword)
                  (map? (:headers message))
                  (update :headers
                          (fn [headers]
                            (into {}
                                  (map (fn [[key value]]
                                         [(if (keyword? key) (name key) (str key)) value]))
                                  headers))))))
            (sort-by #(.getName %)
                     (filter #(and (.isFile %) (.endsWith (.getName %) ".json"))
                             (.listFiles directory))))
      [])))

(declare delete-messages!)

(defn- write-json-atomically!
  "Write, fsync, and atomically install one owner-only JSON message."
  [target message]
  (let [target (.getAbsoluteFile (io/file target))
        parent (.toPath (.getParentFile target))]
    (ensure-directory! (.toFile parent))
    (let [temporary (Files/createTempFile parent ".message-" ".tmp" (make-array FileAttribute 0))]
      (try
        (with-open [channel (FileChannel/open temporary (into-array OpenOption [StandardOpenOption/WRITE]))]
          (let [buffer (ByteBuffer/wrap (.getBytes (json/write-str message) StandardCharsets/UTF_8))]
            (write-fully! (fn [_] (.write channel buffer)) buffer))
          (.force channel true))
        (owner-only! (.toFile temporary) false)
        (atomic-move! temporary (.toPath target))
        (sync-directory! parent)
        target
        (finally
          (Files/deleteIfExists temporary))))))

(defn append-messages!
  "Atomically append messages at unused indices without deleting old files."
  [messages-directory messages]
  (ensure-directory! messages-directory)
  (loop [remaining messages
         index 0
         written []]
    (if-let [message (first remaining)]
      (let [target (io/file messages-directory (format "%06d.json" index))]
        (if (.exists target)
          (recur remaining (inc index) written)
          (do
            (write-json-atomically! target message)
            (recur (rest remaining) (inc index) (conj written target)))))
      written)))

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

(defn delete-collection!
  "Delete one generation's JSON, known crash tempfiles, and directory."
  [messages-directory collection-id]
  (let [directory (io/file messages-directory collection-id)]
    (delete-messages! directory)
    (doseq [temporary-file (.listFiles directory)
            :when (and (.isFile temporary-file)
                       (.startsWith (.getName temporary-file) ".message-")
                       (.endsWith (.getName temporary-file) ".tmp"))]
      (io/delete-file temporary-file))
    (Files/deleteIfExists (.toPath directory))))

(defn reclaim-collections!
  "Delete inactive generations and a consumed current generation."
  [messages-directory current-id consumed?]
  (when current-id
    (doseq [directory (.listFiles (io/file messages-directory))
            :when (and (.isDirectory directory)
                       (re-matches #"[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}" (.getName directory))
                       (or consumed? (not= current-id (.getName directory))))]
      (delete-collection! messages-directory (.getName directory)))))
