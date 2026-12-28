(ns proton-drive.plugin.leftovers
  (:require [clojure.java.io :as io]
            [proton-drive.logic.leftovers :as leftovers])
  (:import [java.io File]
           [java.nio.file Files LinkOption]
           [java.time Instant]))

(defn remove-snapshot!
  "Delete a snapshot folder and its file; the folder's path when it stays behind."
  [^File folder]
  (doseq [file (.listFiles folder)]
    (io/delete-file file true))
  (io/delete-file folder true)
  (when (.exists folder)
    (str folder)))

(defn- skill-dir!
  "The folder of this skill's deps.edn, also when another skill loads it."
  []
  (str (nth (iterate #(.getParentFile ^File %) (io/file (io/resource "proton_drive/plugin/leftovers.clj"))) 4)))

(defn- scheduled!
  "Run every scheduling command; true only when all of them succeed."
  [schedule-command! jobs]
  (try
    (every? #(zero? (:exit (schedule-command! {:arguments % :environment {}}))) jobs)
    (catch Exception _ false)))

(defn report-leftover!
  "Describe a folder left behind; announce it and schedule its retry when configured."
  [cleanup-retry schedule-command! path]
  (if cleanup-retry
    (let [{:keys [retry-at jobs]} (leftovers/cleanup-jobs cleanup-retry (skill-dir!) (Instant/now) path)]
      {:path path :retry-at retry-at :scheduled (scheduled! schedule-command! jobs)})
    {:path path}))

(defn- one-private-copy?
  "True for a real folder holding at most one regular file, following no link."
  [^File folder]
  (let [no-links (into-array [LinkOption/NOFOLLOW_LINKS])
        files (.listFiles folder)]
    (and (Files/isDirectory (.toPath folder) no-links)
         (<= (count files) 1)
         (every? #(Files/isRegularFile (.toPath ^File %) no-links) files))))

(defn clean-up!
  "Delete one leftover snapshot folder, refusing any folder this skill did not make."
  [path]
  (let [folder (io/file path)
        refuse! (fn [reason message] (throw (ex-info message {:reason reason :path path})))]
    (when-not (leftovers/snapshot-folder? (System/getProperty "java.io.tmpdir") path)
      (refuse! :not-a-snapshot "Only an upload's own snapshot folder can be cleaned up"))
    (if-not (Files/exists (.toPath folder) (into-array [LinkOption/NOFOLLOW_LINKS]))
      {:action :already-gone :path path}
      (do
        (when-not (one-private-copy? folder)
          (refuse! :not-a-snapshot "This folder holds more than an upload's one private copy"))
        (when (remove-snapshot! folder)
          (refuse! :leftover-not-removed "The private copy could not be deleted"))
        {:action :removed :path path}))))
