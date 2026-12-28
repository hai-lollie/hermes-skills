(ns proton-drive.plugin.leftovers
  (:require [clojure.java.io :as io]
            [proton-drive.logic.leftovers :as leftovers])
  (:import [java.io File]
           [java.nio.file Files LinkOption]
           [java.nio.file.attribute PosixFilePermission]
           [java.time Instant]))

(def ^:private no-links (into-array [LinkOption/NOFOLLOW_LINKS]))

(defn- gone?
  "True only when the path certainly does not exist, not when it can't be checked."
  [^File path]
  (Files/notExists (.toPath path) no-links))

(defn remove-snapshot!
  "Delete a snapshot folder's known files, then the folder; its path when it stays behind."
  [^File folder files]
  (doseq [file files]
    (io/delete-file file true))
  (io/delete-file folder true)
  (when-not (gone? folder)
    (.getAbsolutePath folder)))

(defn- skill-dir!
  "The folder of this skill's deps.edn, also when another skill loads it."
  []
  (str (nth (iterate #(.getParentFile ^File %) (io/file (io/resource "proton_drive/plugin/leftovers.clj"))) 4)))

(defn- created!
  "Create one job; true only when the scheduler accepts it, whatever else goes wrong."
  [schedule-command! arguments]
  (try
    (zero? (:exit (schedule-command! {:arguments arguments :environment {}})))
    (catch Throwable _ false)))

(defn report-leftover!
  "Describe a folder left behind; with retry settings, schedule its retry and a notice."
  [cleanup-retry schedule-command! path]
  (cond
    (nil? cleanup-retry) {:path path}
    (not (leftovers/printable? path)) {:path path :scheduled false :announced false}
    :else (let [now (Instant/now)
                {:keys [retry-at job]} (leftovers/retry-job cleanup-retry (skill-dir!) now path)
                scheduled? (created! schedule-command! job)
                notice (leftovers/notice-job cleanup-retry now path (when scheduled? retry-at))]
            (cond-> {:path path :scheduled scheduled? :announced (created! schedule-command! notice)}
              scheduled? (assoc :retry-at retry-at)))))

(defn- private-copy
  "The files of an owner-only folder with at most one regular file; nil for any other."
  [^File folder]
  (let [owner-only #{PosixFilePermission/OWNER_READ PosixFilePermission/OWNER_WRITE PosixFilePermission/OWNER_EXECUTE}]
    (when (and (Files/isDirectory (.toPath folder) no-links)
               (every? owner-only (Files/getPosixFilePermissions (.toPath folder) no-links)))
      (when-let [files (some-> (.listFiles folder) vec)]
        (when (and (<= (count files) 1)
                   (every? #(Files/isRegularFile (.toPath ^File %) no-links) files))
          files)))))

(defn clean-up!
  "Delete one leftover snapshot folder, refusing any folder that does not look like one."
  [path]
  (let [folder (io/file path)
        refuse! (fn [reason message] (throw (ex-info message {:reason reason :path path})))]
    (when-not (leftovers/snapshot-folder? (System/getProperty "java.io.tmpdir") path)
      (refuse! :not-a-snapshot "Only an upload's own snapshot folder can be cleaned up"))
    (if (gone? folder)
      {:action :already-gone :path path}
      (let [files (or (private-copy folder)
                      (refuse! :not-a-snapshot "This is not a private folder holding one upload's copy"))]
        (when (remove-snapshot! folder files)
          (refuse! :leftover-not-removed "The private copy could not be deleted"))
        {:action :removed :path path}))))
