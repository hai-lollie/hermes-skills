(ns package-tracker.plugin.tracking-store
  (:require [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io])
  (:import [java.nio.channels FileChannel OverlappingFileLockException]
           [java.nio.file CopyOption Files StandardCopyOption StandardOpenOption]
           [java.nio.file.attribute FileAttribute PosixFilePermissions]))

(defn- whole-value!
  "The one value a file holds, or nil when it cannot be read or holds anything else."
  [path read-next!]
  (try (with-open [reader (java.io.PushbackReader. (io/reader path) 64)]
         (let [value (read-next! reader)]
           (when (= ::end (read-next! reader))
             value)))
       (catch Exception _ nil)))

(defn- maps?
  "Whether a value is a map whose every value is a map."
  [value]
  (and (map? value) (every? map? (vals value))))

(defn- damaged
  "The refusal for a saved file that cannot be used as it is."
  [reason setting]
  (ex-info (str "The file in " setting " is damaged and was left as it is.")
           {:reason reason :problems [[setting "names a damaged file"]]}))

(defn- whole-state?
  "Whether a value is tracking state with well-formed shipments and reminders, if any."
  [{:keys [shipments pending] :as value}]
  (and (map? value)
       (maps? (or shipments {}))
       (maps? (or pending {}))))

(defn read-state!
  "Read durable tracking state; a missing file is a new tracker, a damaged one is refused."
  [path]
  (if (.exists (io/file path))
    (let [state (whole-value! path #(edn/read {:eof ::end} %))]
      (if (whole-state? state)
        state
        (throw (damaged :invalid-state :state-file))))
    {}))

(defn- owner-only
  "The attribute that creates a file readable and writable by its owner only."
  []
  (into-array FileAttribute [(PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))]))

(defn save-state!
  "Write private state through the injected tempfile and atomically rename it."
  [path tempfile state]
  (let [target (.getAbsoluteFile (io/file path))
        temporary (.getAbsoluteFile (io/file tempfile))]
    (.mkdirs (.getParentFile target))
    (.mkdirs (.getParentFile temporary))
    (Files/deleteIfExists (.toPath temporary))
    (Files/createFile (.toPath temporary) (owner-only))
    (spit temporary (pr-str state))
    (try
      (Files/move (.toPath temporary) (.toPath target)
                  (into-array CopyOption [StandardCopyOption/REPLACE_EXISTING
                                          StandardCopyOption/ATOMIC_MOVE]))
      (catch java.nio.file.AtomicMoveNotSupportedException _
        (Files/move (.toPath temporary) (.toPath target)
                    (into-array CopyOption [StandardCopyOption/REPLACE_EXISTING]))))
    state))

(defn read-lookups!
  "Read the lookup log with its keys as text; a missing file holds no lookups."
  [path]
  (if (.exists (io/file path))
    (let [log (whole-value! path #(json/read % :eof-error? false :eof-value ::end))]
      (if (maps? log)
        log
        (throw (damaged :invalid-lookup-log :lookup-log))))
    {}))

(defn save-lookups!
  "Replace the lookup log atomically with a private, readable JSON file."
  [path log]
  (let [target (.getAbsoluteFile (io/file path))
        folder (.getParentFile target)]
    (.mkdirs folder)
    (let [temporary (Files/createTempFile (.toPath folder) "lookups" ".tmp" (owner-only))]
      (try
        (spit (.toFile temporary) (with-out-str (json/pprint log :escape-unicode false :escape-slash false)))
        (Files/move temporary (.toPath target)
                    (into-array CopyOption [StandardCopyOption/REPLACE_EXISTING StandardCopyOption/ATOMIC_MOVE]))
        (finally (Files/deleteIfExists temporary))))
    log))

(def ^:private lock-retry-ms 50)

(defn- exclusive-lock!
  "Take a channel's exclusive lock before the deadline, or refuse as busy."
  [^FileChannel channel deadline]
  (loop []
    (or (try (.tryLock channel) (catch OverlappingFileLockException _ nil))
        (if (neg? (- (System/nanoTime) deadline))
          (do (Thread/sleep (long lock-retry-ms)) (recur))
          (throw (ex-info "Another tracker command is running. Nothing was changed; try again."
                          {:reason :tracker-busy}))))))

(defn with-lock!
  "Run work while holding the state file's lock, waiting at most wait-ms for it."
  [state-file wait-ms work!]
  (let [lock-file (.getAbsoluteFile (io/file (str state-file ".lock")))
        deadline (+ (System/nanoTime) (* wait-ms 1000000))]
    (.mkdirs (.getParentFile lock-file))
    (with-open [channel (FileChannel/open (.toPath lock-file)
                                          #{StandardOpenOption/CREATE StandardOpenOption/WRITE}
                                          (owner-only))
                _lock (exclusive-lock! channel deadline)]
      (work!))))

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

(defn write-messages!
  "Write normalized messages as private JSON files in the runtime directory."
  [messages-directory messages]
  (.mkdirs (io/file messages-directory))
  (mapv (fn [message]
          (let [message-file (io/file messages-directory (str (java.util.UUID/randomUUID) ".json"))]
            (Files/createFile (.toPath message-file) (owner-only))
            (spit message-file (json/write-str message))
            message-file))
        messages))

(defn delete-messages!
  "Delete only temporary JSON messages from the runtime directory."
  [messages-directory]
  (doseq [message-file (.listFiles (io/file messages-directory))
          :when (and (.isFile message-file) (.endsWith (.getName message-file) ".json"))]
    (io/delete-file message-file)))
