(ns proton-drive.plugin.process
  (:require [babashka.process :as process])
  (:import [java.util.concurrent TimeUnit]))

(def ^:private group-exit-wait-ms 5000)

(defn- stop-process-group!
  "Forcibly kill a command's whole process group and wait for its leader to exit."
  [running]
  (let [^Process leader (:proc running)]
    (process/shell {:continue true :out :string :err :string} "kill" "-KILL" "--" (str "-" (.pid leader)))
    (.waitFor leader group-exit-wait-ms TimeUnit/MILLISECONDS)))

(defn- run-with-deadline!
  "Run one command in its own session and stop its whole group after the deadline."
  [command-line environment timeout-ms]
  (let [running (process/process {:cmd (into ["setsid"] command-line)
                                  :extra-env environment :in "" :out :string :err :string})
        finished (deref (future @running) timeout-ms ::timed-out)]
    (when (= ::timed-out finished)
      (stop-process-group! running)
      (throw (ex-info "Command timed out" {:reason :command-timed-out :timeout-ms timeout-ms})))
    (select-keys finished [:exit :out :err])))

(defn command-runner!
  "Build a runner for one executable; a missing binary reports exit 127 like a shell."
  [command timeout-ms]
  (fn [{:keys [arguments environment]}]
    (run-with-deadline! (into [command] arguments) environment timeout-ms)))
