(ns proton-drive.plugin.process
  (:require [babashka.process :as process]))

(defn- run-with-deadline!
  "Run one command with extra environment and stop it after the deadline."
  [command-line environment timeout-ms]
  (let [running (process/process {:cmd command-line :extra-env environment :in "" :out :string :err :string})
        finished (deref running timeout-ms ::timed-out)]
    (when (= ::timed-out finished)
      (process/destroy-tree running)
      (throw (ex-info "Command timed out" {:reason :command-timed-out :timeout-ms timeout-ms})))
    (select-keys finished [:exit :out :err])))

(defn command-runner!
  "Build a runner for one executable, reporting a missing binary as exit 127."
  [command timeout-ms]
  (fn [{:keys [arguments environment]}]
    (try
      (run-with-deadline! (into [command] arguments) environment timeout-ms)
      (catch java.io.IOException _
        {:exit 127 :out "" :err (str command ": command not found")}))))
