(ns proton-drive.process-flow-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [proton-drive.plugin.process :as process]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.lang ProcessHandle]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute PosixFilePermissions]))

(defn- executable-script!
  "Write an executable shell script into a fresh temporary directory."
  [body]
  (let [workspace (str (Files/createTempDirectory "proton-drive-process" (make-array FileAttribute 0)))
        script (io/file workspace "fake-proton-drive")]
    (spit script (str "#!/bin/sh\n" body "\n"))
    (Files/setPosixFilePermissions (.toPath script) (PosixFilePermissions/fromString "rwx------"))
    {:script (str script) :workspace workspace}))

(defflow runner-passes-arguments-and-the-credentials-store-flow
  {:init #(executable-script! "printf '%s|' \"$@\"; printf '%s' \"$PROTON_DRIVE_CREDENTIALS_STORE\"; exit 4")}
  (flow/flow "the runner reports exit and output with the injected environment"
             [script (flow/get-state :script)
              outcome (flow/invoke #((process/command-runner! script 5000)
                                     {:arguments ["filesystem" "info" "--json" "/my-files/a b.pdf"]
                                      :environment {"PROTON_DRIVE_CREDENTIALS_STORE" "pass"}}))]
             (match? {:exit 4 :out "filesystem|info|--json|/my-files/a b.pdf|pass" :err ""} outcome)))

(defflow missing-executable-is-reported-as-exit-127-flow
  {:init #(executable-script! "exit 0")}
  (flow/flow "a missing Drive CLI binary becomes the shell's command-not-found status"
             [workspace (flow/get-state :workspace)
              outcome (flow/invoke #((process/command-runner! (str workspace "/absent-proton-drive") 5000)
                                     {:arguments ["version"] :environment {}}))]
             (match? {:exit 127} outcome)))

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
  (let [{:keys [workspace]} (executable-script! "true")
        pid-file (str workspace "/child.pid")]
    (merge (executable-script! (str/replace body "PIDFILE" pid-file)) {:pid-file pid-file})))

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
