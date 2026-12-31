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
      (cond
        (= :broken-link local-settings) (Files/createSymbolicLink (.toPath (io/file folder "config.local.edn"))
                                                                  (.toPath (io/file folder "gone.edn"))
                                                                  (make-array FileAttribute 0))
        local-settings (spit (io/file folder "config.local.edn") local-settings))
      (check! folder)
      (finally (delete-folder! folder)))))

(defn- week!
  "Run the real command from another folder and read what it printed."
  [folder input & words]
  (let [{:keys [exit out err]} (apply shell/sh (concat ["bb" "--config" (str (io/file folder "bb.edn")) "week"] words
                                                       [:in input :dir "/" :env {"PATH" (System/getenv "PATH")
                                                                                 "HOME" "/home/user"}]))]
    {:exit exit
     :out out
     :err err
     :answer (when-not (= ["help"] words)
               (json/read-str (if (zero? exit) out err) :key-fn keyword))}))

(def account {:plan "Todoist Free" :timezone "UTC"})

(deftest a-fresh-install-works-without-any-local-setting
  (with-installed-skill!
    nil
    (fn [folder]
      (is (match? {:exit 0 :err "" :answer {:ready true}} (week! folder "" "check-config")))
      (is (match? {:exit 0 :answer {:strategies #(= 9 (count %))}} (week! folder "" "strategies")))
      (let [{:keys [today calls]} (:answer (week! folder (json/write-str {:account account}) "queries"))
            input (json/write-str {:account account
                                   :today today
                                   :finished []
                                   :tasks [{:id "a1" :content "Água 1/2 🎀" :description "Deadline: 2020-01-02"}]})]
        (is (= [["tasks" "find-tasks"] ["finished" "find-completed-tasks"]] (map (juxt :into :tool) calls)))
        (is (match? {:exit 0
                     :out #"Água 1/2 🎀"
                     :answer {:top [{:id "a1" :when "Overdue 2 Jan 2020" :strategy "priority-and-overdue"}]
                              :card {:entry {:subject "todoist:focus-and-week-deadlines"}}
                              :report {:feed "Todoist"}
                              :skill-steer "/home/user/.hermes/local/todoist-weekly-deadlines/skill-steer.md"}}
                    (week! folder input "card")))
        (is (match? {:exit 0 :answer {:top [{:id "a1" :strategy "random"}]}}
                    (week! folder input "card" "--strategies=random" "--max=1")))))))

(deftest every-strategy-runs-in-babashka
  (with-installed-skill!
    nil
    (fn [folder]
      (let [today (:today (:answer (week! folder (json/write-str {:account account}) "queries")))
            task {:id "a1" :content "01 Dig" :projectId "p" :duration "10m" :dueDate today}
            input (fn [day] (json/write-str {:account account
                                             :today today
                                             :finished [{:id "z" :content "Rest" :projectId "p"
                                                         :completedAt "2020-01-01T10:00:00Z"}]
                                             :tasks [(assoc task :dueDate day)]}))]
        (doseq [{strategy :name} (:strategies (:answer (week! folder "" "strategies")))
                :let [day (if (re-find #"overdue" strategy) "2020-01-01" today)]]
          (is (match? {:exit 0 :answer {:top [{:id "a1" :strategy strategy}]}}
                      (week! folder (input day) "card" (str "--strategies=" strategy)))
              strategy))))))

(deftest a-refusal-goes-to-the-error-stream-with-its-reason
  (with-installed-skill!
    "{:top {:max 0}}"
    (fn [folder]
      (is (match? {:exit 1
                   :out ""
                   :answer {:refused "invalid-settings" :explanation string? :settings [["top" "max"]]}}
                  (week! folder "" "check-config")))))
  (with-installed-skill!
    nil
    (fn [folder]
      (doseq [input ["{\"account\":" "" "[]" "{} {}" "{}, {}" "{} rest" "{}] rest"]]
        (is (match? {:exit 1 :out "" :answer {:refused "unreadable-input"}} (week! folder input "card")) input))
      (is (match? {:exit 1 :answer {:refused "unknown-command"}} (week! folder "" "publish"))))))

(deftest settings-that-cannot-be-read-stop-everything-but-help
  (doseq [local ["{:top " "" "[]" "{} {:excluded-labels [\"waiting\"]}" "{}] {:top {:max 2}}"
                 "{} :todoist-weekly-deadlines.plugin.cli/end {:top {:max 2}}" :broken-link]]
    (with-installed-skill!
      local
      (fn [folder]
        (is (match? {:exit 1 :answer {:refused "unreadable-settings"}} (week! folder "" "check-config")) local)
        (is (match? {:exit 0 :out #"bb week card"} (week! folder "" "help")) local)))))

(deftest a-local-file-is-laid-over-the-public-settings
  (with-installed-skill!
    "; my own\n{:excluded-labels [\"waiting\"] :top {:max 2}} ; the end"
    (fn [folder]
      (is (match? {:excluded-labels ["waiting"] :top {:max 2 :days-ahead 14} :deadline-marker "Deadline:"
                   :skill-steer "/hermes/local/todoist-weekly-deadlines/skill-steer.md"}
                  (cli/load-settings! (io/file folder "config.edn") "/hermes"))))))

(deftest the-example-settings-are-usable
  (with-installed-skill!
    (slurp "config.local.example.edn")
    (fn [folder]
      (is (match? {:exit 0 :answer {:ready true}} (week! folder "" "check-config"))))))
