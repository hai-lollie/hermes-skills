(ns proton-pass.plugin.process
  (:require [babashka.process :as process]
            [clojure.string :as str])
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
  "Build a runner that calls one executable with request arguments and environment."
  [command timeout-ms]
  (fn [{:keys [arguments environment]}]
    (run-with-deadline! (into [command] arguments) environment timeout-ms)))

(defn secret-reader!
  "Build a reader that returns the first line of a password-store entry."
  [command-prefix timeout-ms]
  (fn [entry]
    (let [{:keys [exit out]} (run-with-deadline! (conj (vec command-prefix) entry) {} timeout-ms)]
      (when-not (zero? exit)
        (throw (ex-info "Password-store entry is unavailable"
                        {:reason :secret-unavailable :entry entry :exit exit})))
      (first (str/split-lines out)))))
