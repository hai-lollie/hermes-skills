(ns proton-pass.plugin.process
  (:require [babashka.process :as process]
            [proton-pass.logic.process-group :as process-group]
            [clojure.string :as str])
  (:import [java.util.concurrent TimeUnit]))

(def ^:private cleanup-wait-ms 2000)

(defn- remaining-ms!
  "Return the milliseconds left before a deadline, never negative."
  [stop-at]
  (max 0 (- stop-at (System/currentTimeMillis))))

(defn- bounded-run!
  "Run a short helper command, giving up when its wait runs out."
  [command-line wait-ms]
  (let [helper (process/process {:cmd command-line :in "" :out :string :err :string})
        finished (deref helper wait-ms nil)]
    (when-not finished
      (process/destroy helper {:force true}))
    finished))

(defn- group-alive!
  "Tell whether a process group may still have members; an unclear probe counts as alive."
  [group-id wait-ms]
  (not (process-group/group-gone? (bounded-run! ["pgrep" "-g" (str group-id)] wait-ms))))

(defn- stop-process-group!
  "Kill what remains of a command's process group; confirm it is gone by one deadline."
  [running group-alive?!]
  (let [^Process leader (:proc running)
        group-id (.pid leader)
        stop-at (+ (System/currentTimeMillis) cleanup-wait-ms)]
    (bounded-run! ["kill" "-KILL" "--" (str "-" group-id)] (remaining-ms! stop-at))
    (.waitFor leader (remaining-ms! stop-at) TimeUnit/MILLISECONDS)
    (loop []
      (cond
        (not (group-alive?! group-id (remaining-ms! stop-at))) true
        (zero? (remaining-ms! stop-at)) false
        :else (do (Thread/sleep 20) (recur))))))

(defn- run-with-deadline!
  "Run one command in its own session, then stop and confirm its whole process group."
  [command-line environment timeout-ms group-alive?!]
  (let [running (process/process {:cmd (into ["setsid"] command-line)
                                  :extra-env environment :in "" :out :string :err :string})
        finished (deref (future @running) timeout-ms ::timed-out)
        stopped? (stop-process-group! running group-alive?!)]
    (cond
      (not stopped?) (throw (ex-info "The command's processes could not be confirmed stopped"
                                     {:reason :cleanup-failed :timeout-ms timeout-ms}))
      (= ::timed-out finished) (throw (ex-info "Command timed out" {:reason :command-timed-out :timeout-ms timeout-ms}))
      :else (select-keys finished [:exit :out :err]))))

(defn command-runner!
  "Build a runner for one executable; a missing binary reports exit 127 like a shell."
  ([command timeout-ms] (command-runner! command timeout-ms {}))
  ([command timeout-ms {:keys [group-alive?!] :or {group-alive?! group-alive!}}]
   (fn [{:keys [arguments environment]}]
     (run-with-deadline! (into [command] arguments) environment timeout-ms group-alive?!))))

(defn secret-reader!
  "Build a reader that returns the first line of a password-store entry."
  [command-prefix timeout-ms]
  (fn [entry]
    (let [{:keys [exit out]} (run-with-deadline! (conj (vec command-prefix) entry) {} timeout-ms group-alive!)]
      (when-not (zero? exit)
        (throw (ex-info "Password-store entry is unavailable"
                        {:reason :secret-unavailable :entry entry :exit exit})))
      (first (str/split-lines out)))))
