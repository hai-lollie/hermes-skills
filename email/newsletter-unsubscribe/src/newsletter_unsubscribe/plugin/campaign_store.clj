(ns newsletter-unsubscribe.plugin.campaign-store
  (:require [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.nio ByteBuffer]
           [java.nio.channels FileChannel]
           [java.nio.charset StandardCharsets]
           [java.nio.file AtomicMoveNotSupportedException CopyOption Files LinkOption OpenOption StandardCopyOption StandardOpenOption]
           [java.nio.file.attribute FileAttribute PosixFileAttributes PosixFilePermissions]
           [java.security MessageDigest]))

(defn- owner-only!
  "Restrict one runtime path to its owner on a POSIX filesystem."
  [path directory?]
  (Files/setPosixFilePermissions (.toPath (io/file path))
                                 (PosixFilePermissions/fromString
                                  (if directory? "rwx------" "rw-------"))))

(declare sync-directory! write-fully! atomic-move!)

(defn- trusted-directory?
  "Accept only owner-controlled non-symlink directories for journals."
  [directory]
  (try
    (let [attributes (Files/readAttributes (.toPath directory) PosixFileAttributes
                                           (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))
          permissions (set (map str (.permissions attributes)))]
      (and (.isDirectory attributes)
           (= (System/getProperty "user.name") (.getName (.owner attributes)))
           (not-any? #{"GROUP_WRITE" "OTHERS_WRITE"} permissions)))
    (catch java.nio.file.NoSuchFileException _ false)))

(defn- journal-name
  "Derive a stable journal filename for one absolute directory path."
  [directory]
  (let [digest (.digest (MessageDigest/getInstance "SHA-256")
                        (.getBytes (.getAbsolutePath directory) StandardCharsets/UTF_8))]
    (str ".newsletter-init-" (apply str (map #(format "%02x" %) digest)) ".edn")))

(defn- pending-journals!
  "Find trusted journals sharing at least one target ancestor."
  [directory existing-root]
  (let [target-ancestors (set (map #(.getAbsolutePath %)
                                   (take-while some? (iterate #(.getParentFile %) directory))))
        trusted-roots (take-while trusted-directory?
                                  (take-while some? (iterate #(.getParentFile %) existing-root)))]
    (vec
     (for [root trusted-roots
           journal (.listFiles root)
           :when (and (str/starts-with? (.getName journal) ".newsletter-init-")
                      (str/ends-with? (.getName journal) ".edn")
                      (Files/isRegularFile (.toPath journal)
                                           (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])))
           :let [pending (try
                           (edn/read-string (slurp journal))
                           (catch java.io.FileNotFoundException _ nil))
                 original-paths (mapv #(.getAbsolutePath (io/file %)) (:directories pending))
                 relevant-paths (filterv target-ancestors original-paths)]
           :when (seq relevant-paths)]
       {:journal journal
        :directories (mapv io/file relevant-paths)
        :complete? (= (set original-paths) (set relevant-paths))}))))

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
  "Create directories and recover trusted unfinished ancestor syncs."
  [path]
  (let [directory (.getAbsoluteFile (io/file path))
        ancestors (take-while some? (iterate #(.getParentFile %) directory))
        new-directories (->> ancestors (remove #(.exists %)) reverse vec)
        existing-root (some #(when (.exists %) %) ancestors)
        recovered (pending-journals! directory existing-root)
        own-journal (io/file existing-root (journal-name directory))
        own-pending (some #(when (= own-journal (:journal %)) %) recovered)
        own-needed? (and (seq new-directories) (nil? own-pending))
        pending (cond-> (vec recovered)
                  own-needed? (conj {:journal own-journal
                                     :directories new-directories
                                     :complete? true}))]
    (when own-needed?
      (when-not (trusted-directory? existing-root)
        (throw (ex-info "Refusing to write an initialization journal in an untrusted directory"
                        {:directory (str existing-root)})))
      (write-pending-journal! own-journal directory new-directories))
    (when (seq pending)
      (Files/createDirectories (.toPath directory) (make-array FileAttribute 0))
      (doseq [{pending-directories :directories} pending
              pending-directory pending-directories]
        (owner-only! pending-directory true)
        (sync-directory! (.toPath (.getParentFile pending-directory))))
      (doseq [{:keys [journal complete?]} pending
              :when complete?]
        (Files/deleteIfExists (.toPath journal))
        (sync-directory! (.toPath (.getParentFile journal)))))
    (owner-only! directory true)
    (vec (distinct (mapcat :directories pending)))))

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
  "Read normalized JSON messages in filename order, keeping header names as text."
  [messages-directory]
  (let [directory (io/file messages-directory)]
    (if (.exists directory)
      (mapv (fn [message-file]
              (let [message (json/read-str (slurp message-file) :key-fn keyword)]
                (cond-> message
                  (:headers message) (update :headers update-keys name))))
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

(defn append-messages!
  "Add transient mail after the files already staged, as owner-only JSON files."
  [messages-directory messages]
  (ensure-directory! messages-directory)
  (let [used (into #{} (keep #(some->> (.getName %) (re-matches #"(\d{6,})\.json") second parse-long))
                   (.listFiles (io/file messages-directory)))
        first-free (if (seq used) (inc (apply max used)) 0)]
    (mapv (fn [index message]
            (let [message-file (io/file messages-directory (format "%06d.json" index))]
              (spit message-file (json/write-str message))
              (owner-only! message-file false)
              message-file))
          (iterate inc first-free)
          messages)))

(defn delete-messages!
  "Delete only temporary JSON messages from the runtime directory."
  [messages-directory]
  (doseq [message-file (.listFiles (io/file messages-directory))
          :when (and (.isFile message-file) (.endsWith (.getName message-file) ".json"))]
    (io/delete-file message-file)))
