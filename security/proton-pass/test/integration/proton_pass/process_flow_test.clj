(ns proton-pass.process-flow-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [proton-pass.plugin.process :as process]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.lang ProcessHandle]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute PosixFilePermissions]))

(defn- executable-script!
  "Write an executable shell script into a fresh temporary directory."
  [script-name body]
  (let [workspace (str (Files/createTempDirectory "proton-pass-process" (make-array FileAttribute 0)))
        script (io/file workspace script-name)]
    (spit script (str "#!/bin/sh\n" body "\n"))
    (Files/setPosixFilePermissions (.toPath script) (PosixFilePermissions/fromString "rwx------"))
    {:workspace workspace :script (str script)}))

(defflow command-runner-passes-arguments-and-environment-flow
  {:init #(executable-script! "fake-pass-cli"
                              (str "printf '%s|' \"$@\"; printf '%s|%s' \"$PROTON_PASS_AGENT_REASON\" "
                                   "\"$(command -v sh >/dev/null && echo path-kept)\"; echo oops >&2; exit 3"))}
  (flow/flow "the runner keeps PATH, adds variables and reports exit, output and errors"
             [script (flow/get-state :script)
              outcome (flow/invoke #((process/command-runner! script 5000)
                                     {:arguments ["item" "view" "--field" "a b"]
                                      :environment {"PROTON_PASS_AGENT_REASON" "Check runner"}}))]
             (match? {:exit 3 :out "item|view|--field|a b|Check runner|path-kept" :err "oops\n"}
                     outcome)))

(defflow secret-reader-returns-the-first-line-only-flow
  {:init #(executable-script! "fake-pass" "printf 'pst_synthetic::key\\nnotes line\\n'")}
  (flow/flow "the password-store entry's first line is the secret"
             [script (flow/get-state :script)
              secret (flow/invoke #((process/secret-reader! [script "show"] 5000) "hermes/proton-pass-pat"))]
             (match? "pst_synthetic::key" secret)))

(defflow secret-reader-refuses-a-missing-entry-flow
  {:init #(executable-script! "fake-pass" "echo 'Error: hermes/missing is not in the password store.' >&2; exit 1")}
  (flow/flow "a missing entry is refused without echoing the store's output"
             [script (flow/get-state :script)
              refusal (flow/invoke #(try ((process/secret-reader! [script "show"] 5000) "hermes/missing")
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
             (match? {:reason :secret-unavailable :entry "hermes/missing" :exit 1} refusal)))

(defn- recorded-pid
  "Read the child process id a fixture script recorded, waiting briefly for the file."
  [pid-file]
  (loop [attempts 50]
    (let [text (when (.exists (io/file pid-file)) (str/trim (slurp pid-file)))]
      (cond
        (seq text) (Long/parseLong text)
        (zero? attempts) nil
        :else (do (Thread/sleep 20) (recur (dec attempts)))))))

(defn- exited-within?
  "Tell whether a process id stops being alive before the deadline in milliseconds."
  [pid deadline-ms]
  (let [stop-at (+ (System/currentTimeMillis) deadline-ms)]
    (loop []
      (let [alive? (.orElse (.map (ProcessHandle/of pid) (reify java.util.function.Function
                                                           (apply [_ handle] (.isAlive ^ProcessHandle handle))))
                            false)]
        (cond
          (not alive?) true
          (> (System/currentTimeMillis) stop-at) false
          :else (do (Thread/sleep 50) (recur)))))))

(defn- stop-recorded-child
  "Kill a fixture's recorded child if a failed assertion left it running."
  [{:keys [pid-file]}]
  (when-let [pid (recorded-pid pid-file)]
    (.ifPresent (ProcessHandle/of pid) (reify java.util.function.Consumer
                                         (accept [_ handle] (.destroyForcibly ^ProcessHandle handle))))))

(defn- child-recording-script!
  "Write a fixture script whose background child records its process id."
  [body]
  (let [{:keys [workspace]} (executable-script! "pid-dir" "true")
        pid-file (str workspace "/child.pid")]
    (merge (executable-script! "fake-pass-cli" (str/replace body "PIDFILE" pid-file)) {:pid-file pid-file})))

(defn- timed-out-run
  "Run a fixture past a 300 ms deadline and report refusal, elapsed time and child exit."
  [script pid-file]
  (let [started (System/nanoTime)
        refusal (try ((process/command-runner! script 300) {:arguments [] :environment {}})
                     (catch clojure.lang.ExceptionInfo e (ex-data e)))
        elapsed-ms (/ (- (System/nanoTime) started) 1e6)
        pid (recorded-pid pid-file)]
    {:refusal refusal
     :within-deadline? (< elapsed-ms 2500)
     :child-recorded? (some? pid)
     :child-exited? (boolean (and pid (exited-within? pid 3000)))}))

(defflow detached-child-holding-output-is-stopped-at-the-deadline-flow
  {:init #(child-recording-script! "sleep 30 & echo $! > PIDFILE; echo parent-done")
   :cleanup stop-recorded-child}
  (flow/flow "a child that keeps the output pipe open after its parent exits cannot outlive the deadline"
             [script (flow/get-state :script)
              pid-file (flow/get-state :pid-file)
              outcome (flow/invoke #(timed-out-run script pid-file))]
             (match? {:refusal {:reason :command-timed-out}
                      :within-deadline? true :child-recorded? true :child-exited? true}
                     outcome)))

(defflow command-ignoring-termination-is-killed-flow
  {:init #(child-recording-script! "trap '' TERM; sleep 30 & echo $! > PIDFILE; wait")
   :cleanup stop-recorded-child}
  (flow/flow "a command that ignores graceful termination is forcibly stopped with its children"
             [script (flow/get-state :script)
              pid-file (flow/get-state :pid-file)
              outcome (flow/invoke #(timed-out-run script pid-file))]
             (match? {:refusal {:reason :command-timed-out}
                      :within-deadline? true :child-recorded? true :child-exited? true}
                     outcome)))
