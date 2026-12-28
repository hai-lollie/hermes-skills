(ns proton-drive.logic.leftovers
  (:require [clojure.string :as str])
  (:import [java.time Duration Instant]
           [java.time.temporal ChronoUnit]))

(defn snapshot-folder?
  "True for the absolute path of a folder this skill made for an upload's private copy."
  [temporary-dir path]
  (let [[_ parent folder] (re-matches #"(/.*)/([^/]+)" path)]
    (and (some? parent)
         (not-any? #{"." ".."} (str/split parent #"/"))
         (boolean (or (and (str/ends-with? parent "/staging") (re-matches #"snapshot\d+" folder))
                      (and (= temporary-dir parent) (re-matches #"proton-drive-snapshot\d+" folder)))))))

(defn- shell-quoted
  "One argument in single quotes for a POSIX shell."
  [argument]
  (str "'" (str/replace argument "'" "'\\''") "'"))

(defn- job
  "Arguments that schedule one job for one exact time; a missed run is caught up."
  [instant prompt label deliver]
  ["cron" "create" (str instant) prompt "--name" (str "Proton Drive " label) "--deliver" deliver "--catch-up" "on"])

(defn cleanup-jobs
  "Plan a notice one minute from now and one clean-up retry for a folder left behind."
  [{:keys [deliver after-minutes]} skill-dir ^Instant now path]
  (let [now (.truncatedTo now ChronoUnit/SECONDS)
        retry-at (.plus now (Duration/ofMinutes after-minutes))
        command (str "clojure -X:run :command :clean-up :leftover-path " (shell-quoted (pr-str path)))
        notice (str "Use no tools. Tell the user, in one or two short sentences: a Proton Drive upload could not delete "
                    "its private temporary copy in " path ", and a retry is scheduled for " retry-at
                    " (UTC; give it in the user's local time).")
        retry (str "Run exactly this command once, in the current folder: " command "\n"
                   "If it prints :removed or :already-gone, tell the user in one short sentence that the temporary copy "
                   "of the Proton Drive upload is gone. Otherwise tell the user that it is still there, name the folder "
                   path " and ask them to delete it by hand. Delete nothing yourself and run nothing else.")]
    {:retry-at (str retry-at)
     :jobs [(job (.plusSeconds now 60) notice "copy left behind" deliver)
            (into (job retry-at retry "copy clean-up retry" deliver) ["--workdir" skill-dir])]}))
