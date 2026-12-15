(ns proton-pass.plugin.process
  (:require [babashka.process :as process]
            [clojure.string :as str]))

(defn- run-with-deadline!
  "Run one command with extra environment variables and stop it after the deadline."
  [command-line environment timeout-ms]
  (let [running (process/process {:cmd command-line
                                  :extra-env environment
                                  :in ""
                                  :out :string
                                  :err :string})
        finished (deref running timeout-ms ::timed-out)]
    (when (= ::timed-out finished)
      (process/destroy-tree running)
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
