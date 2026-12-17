(ns package-tracker.workspace
  (:require [clojure.java.io :as io])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(def ^:private created (atom []))

(defn workspace!
  "Create a throwaway workspace outside the skill tree and remember it for deletion."
  [prefix]
  (let [directory (str (Files/createTempDirectory prefix (make-array FileAttribute 0)))]
    (swap! created conj directory)
    directory))

(defn delete-workspace!
  "Restore owner permissions and delete one workspace tree."
  [directory]
  (let [files (file-seq (io/file directory))]
    (doseq [file files]
      (.setWritable file true true)
      (.setReadable file true true)
      (.setExecutable file true true))
    (doseq [file (reverse files)]
      (io/delete-file file true))))

(defn delete-workspaces-fixture
  "A clojure.test fixture deleting every workspace its tests created."
  [run-tests]
  (try
    (run-tests)
    (finally
      (let [directories (first (reset-vals! created []))]
        (run! delete-workspace! directories)))))
