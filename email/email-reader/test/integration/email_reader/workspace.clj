(ns email-reader.workspace
  (:require [clojure.java.io :as io])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn workspace!
  "Create a private throwaway directory for one flow."
  []
  (str (Files/createTempDirectory "email-reader-flow" (make-array FileAttribute 0))))

(defn delete-workspace!
  "Restore owner write permission and delete the directory tree."
  [workspace]
  (let [root (io/file workspace)
        files (reverse (file-seq root))]
    (doseq [file (file-seq root)]
      (.setWritable file true true)
      (.setReadable file true true)
      (.setExecutable file true true))
    (doseq [file files]
      (io/delete-file file true))))

(defn workspace-state!
  "Flow state holding a fresh private workspace, for a defflow :init."
  []
  {:workspace (workspace!)})

(defn cleanup-workspace!
  "Delete the flow's workspace, for a defflow :cleanup."
  [state]
  (delete-workspace! (:workspace state)))
