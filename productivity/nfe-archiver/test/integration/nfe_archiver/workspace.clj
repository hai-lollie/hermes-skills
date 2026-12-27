(ns nfe-archiver.workspace
  (:require [clojure.java.io :as io])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(def ^:private created (atom []))

(defn- delete-tree!
  "Restore owner permissions and delete one temporary tree."
  [path]
  (let [files (file-seq (io/file path))]
    (doseq [file files]
      (.setWritable file true true)
      (.setReadable file true true)
      (.setExecutable file true true))
    (doseq [file (reverse files)]
      (io/delete-file file true))))

(defonce cleanup-at-exit
  (.addShutdownHook (Runtime/getRuntime)
                    (Thread. ^Runnable (fn [] (run! delete-tree! @created)))))

(defn workspace!
  "Create a throwaway directory, deleted when the test JVM exits."
  [prefix]
  (let [directory (str (Files/createTempDirectory prefix (make-array FileAttribute 0)))]
    (swap! created conj directory)
    directory))

(defn temp-file!
  "Create a throwaway file, deleted when the test JVM exits."
  [prefix suffix]
  (let [file (Files/createTempFile prefix suffix (make-array FileAttribute 0))]
    (swap! created conj (str file))
    file))

(defn refusing-deletes
  "An `io/delete-file` stand-in that keeps the file, records its path and fails like it."
  [refused]
  (fn [file & [silently]]
    (swap! refused conj (str file))
    (or silently (throw (java.io.IOException. (str "Couldn't delete " file))))))
