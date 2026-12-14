(ns package-tracker.plugin.tracking-store
  (:require [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io])
  (:import [java.nio.file CopyOption Files StandardCopyOption]))

(defn read-edn!
  "Read one EDN file, returning an empty map when it is absent."
  [path]
  (if (.exists (io/file path))
    (edn/read-string (slurp path))
    {}))

(defn read-state!
  "Read durable tracking state from disk."
  [path]
  (read-edn! path))

(defn save-state!
  "Write state through the injected tempfile and atomically rename it."
  [path tempfile state]
  (let [target (.getAbsoluteFile (io/file path))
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
  "Write normalized messages as JSON files in the runtime directory."
  [messages-directory messages]
  (.mkdirs (io/file messages-directory))
  (mapv (fn [message]
          (let [message-file (io/file messages-directory (str (java.util.UUID/randomUUID) ".json"))]
            (spit message-file (json/write-str message))
            message-file))
        messages))

(defn delete-messages!
  "Delete only temporary JSON messages from the runtime directory."
  [messages-directory]
  (doseq [message-file (.listFiles (io/file messages-directory))
          :when (and (.isFile message-file) (.endsWith (.getName message-file) ".json"))]
    (io/delete-file message-file)))
