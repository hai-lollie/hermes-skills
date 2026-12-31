(ns todoist-weekly-deadlines.command-flow-test
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [todoist-weekly-deadlines.plugin.cli :as cli])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- delete-folder!
  "Delete a test's folder; links inside it go, what they lead to stays."
  [^java.io.File folder]
  (doseq [^java.io.File entry (.listFiles folder)]
    (io/delete-file entry))
  (io/delete-file folder))

(defn- with-installed-skill!
  "Run a check against a copy of the installed skill with some local settings."
  [local-settings check!]
  (let [folder (.toFile (Files/createTempDirectory "todoist-week" (make-array FileAttribute 0)))]
    (try
      (doseq [file ["bb.edn" "config.edn"]]
        (io/copy (io/file file) (io/file folder file)))
      (Files/createSymbolicLink (.toPath (io/file folder "src")) (.toPath (.getAbsoluteFile (io/file "src")))
                                (make-array FileAttribute 0))
      (when local-settings
        (spit (io/file folder "config.local.edn") local-settings))
      (check! folder)
      (finally (delete-folder! folder)))))

(defn- week!
  "Run the real command from another folder and read what it printed."
  [folder input & words]
  (let [{:keys [exit out err]} (apply shell/sh (concat ["bb" "--config" (str (io/file folder "bb.edn")) "week"] words
                                                       [:in input :dir "/" :env {"PATH" (System/getenv "PATH")
                                                                                 "HOME" "/home/user"}]))]
    {:exit exit :out out :err err :answer (json/read-str (if (zero? exit) out err) :key-fn keyword)}))

(deftest a-fresh-install-works-without-any-local-setting
  (with-installed-skill!
    nil
    (fn [folder]
      (is (match? {:exit 0 :err "" :answer {:ready true}} (week! folder "" "check-config")))
      (let [task {:id "a1" :content "Água 1/2 🎀" :description "Deadline: 2020-01-02"}
            input (json/write-str {:account {:plan "Todoist Free" :timezone "UTC"} :tasks [task]})]
        (is (match? {:exit 0
                     :out #"Água 1/2 🎀"
                     :answer {:offered [{:id "a1" :title "Água 1/2 🎀" :when "Overdue 2 Jan 2020"}]
                              :skill-steer "/home/user/.hermes/local/todoist-weekly-deadlines/skill-steer.md"}}
                    (week! folder input "review")))
        (is (match? {:exit 0 :answer {:card {:entry {:subject "todoist:focus-and-week-deadlines"}}}}
                    (week! folder input "card" "--focus=a1")))))))

(deftest a-refusal-goes-to-the-error-stream-with-its-reason
  (with-installed-skill!
    "{:focus {:max 0}}"
    (fn [folder]
      (is (match? {:exit 1
                   :out ""
                   :answer {:refused "invalid-settings" :explanation string? :settings [["focus" "max"]]}}
                  (week! folder "" "check-config")))))
  (with-installed-skill!
    nil
    (fn [folder]
      (is (match? {:exit 1 :out "" :answer {:refused "unreadable-input"}} (week! folder "{\"account\":" "review")))
      (is (match? {:exit 1 :answer {:refused "unknown-command"}} (week! folder "" "publish")))))
  (with-installed-skill!
    "{:focus "
    (fn [folder]
      (is (match? {:exit 1 :answer {:refused "unreadable-settings"}} (week! folder "" "check-config"))))))

(deftest a-local-file-is-laid-over-the-public-settings
  (with-installed-skill!
    "{:excluded-labels [\"waiting\"] :focus {:max 2}}"
    (fn [folder]
      (is (match? {:excluded-labels ["waiting"] :focus {:max 2 :days-ahead 14} :deadline-marker "Deadline:"}
                  (cli/load-settings! (io/file folder "config.edn") "/hermes"))))))

(deftest the-example-settings-are-usable
  (with-installed-skill!
    (slurp "config.local.example.edn")
    (fn [folder]
      (is (match? {:exit 0 :answer {:ready true}} (week! folder "" "check-config"))))))
