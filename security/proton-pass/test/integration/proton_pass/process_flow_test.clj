(ns proton-pass.process-flow-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [proton-pass.plugin.process :as process]
            [proton-pass.workspace :as workspace]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.lang ProcessHandle]
           [java.nio.file Files]
           [java.nio.file.attribute PosixFilePermissions]))

(defn- executable-script!
  "Write an executable shell script into a fresh temporary directory."
  [script-name body]
  (let [workspace (workspace/workspace!)
        script (io/file workspace script-name)]
    (spit script (str "#!/bin/sh\n" body "\n"))
    (Files/setPosixFilePermissions (.toPath script) (PosixFilePermissions/fromString "rwx------"))
    {:workspace workspace :script (str script)}))

(defflow command-runner-passes-arguments-and-environment-flow
  {:init #(executable-script! "fake-pass-cli"
                              (str "printf '%s|' \"$@\"; printf '%s|%s' \"$PROTON_PASS_AGENT_REASON\" "
                                   "\"$(command -v sh >/dev/null && echo path-kept)\"; echo oops >&2; exit 3"))
   :cleanup workspace/delete-workspace!}
  (flow/flow "the runner keeps PATH, adds variables and reports exit, output and errors"
             [script (flow/get-state :script)
              outcome (flow/invoke #((process/command-runner! script 5000)
                                     {:arguments ["item" "view" "--field" "a b"]
                                      :environment {"PROTON_PASS_AGENT_REASON" "Check runner"}}))]
             (match? {:exit 3 :out "item|view|--field|a b|Check runner|path-kept" :err "oops\n"}
                     outcome)))

(defflow secret-reader-returns-the-first-line-only-flow
  {:init #(executable-script! "fake-pass" "printf 'pst_synthetic::key\\nnotes line\\n'")
   :cleanup workspace/delete-workspace!}
  (flow/flow "the password-store entry's first line is the secret"
             [script (flow/get-state :script)
              secret (flow/invoke #((process/secret-reader! [script "show"] 5000) "hermes/proton-pass-pat"))]
             (match? "pst_synthetic::key" secret)))

(defflow secret-reader-refuses-a-missing-entry-flow
  {:init #(executable-script! "fake-pass" "echo 'Error: hermes/missing is not in the password store.' >&2; exit 1")
   :cleanup workspace/delete-workspace!}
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

(defn- stop-recorded-child!
  "Kill a fixture's recorded child if a failed assertion left it running, then delete its workspace."
  [{:keys [pid-file] :as fixture}]
  (when-let [pid (recorded-pid pid-file)]
    (.ifPresent (ProcessHandle/of pid) (reify java.util.function.Consumer
                                         (accept [_ handle] (.destroyForcibly ^ProcessHandle handle))))
    (when-not (exited-within? pid 5000)
      (throw (ex-info "The fixture's child is still running" {:pid pid :workspace (:workspace fixture)}))))
  (workspace/delete-workspace! fixture))

(defn- child-recording-script!
  "Write a fixture script whose background child records its process id beside the script."
  [body]
  (let [fixture (executable-script! "fake-pass-cli" (str/replace body "PIDFILE" "\"${0%/*}/child.pid\""))]
    (assoc fixture :pid-file (str (:workspace fixture) "/child.pid"))))

(defn- timed-out-run
  "Run a fixture with a 300 ms deadline; report the result, elapsed time and child exit at return."
  [script pid-file]
  (let [started (System/nanoTime)
        refusal (try ((process/command-runner! script 300) {:arguments [] :environment {}})
                     (catch clojure.lang.ExceptionInfo e (ex-data e)))
        elapsed-ms (/ (- (System/nanoTime) started) 1e6)
        pid (recorded-pid pid-file)]
    {:refusal refusal
     :within-deadline? (< elapsed-ms 2500)
     :child-recorded? (some? pid)
     :child-exited? (boolean (and pid (exited-within? pid 0)))}))

(defflow detached-child-holding-output-is-stopped-at-the-deadline-flow
  {:init #(child-recording-script! "sleep 30 & echo $! > PIDFILE; echo parent-done")
   :cleanup stop-recorded-child!}
  (flow/flow "a detached child never outlives the run, whether it times out or the parent's output closes"
             [script (flow/get-state :script)
              pid-file (flow/get-state :pid-file)
              outcome (flow/invoke #(timed-out-run script pid-file))]
             (match? {:settled? true :within-deadline? true :child-recorded? true :child-exited? true}
                     (assoc outcome :settled? (let [{:keys [reason exit out]} (:refusal outcome)]
                                                (or (= :command-timed-out reason)
                                                    (and (zero? exit) (= "parent-done\n" out))))))))

(defflow command-ignoring-termination-is-killed-flow
  {:init #(child-recording-script! "trap '' TERM; sleep 30 & echo $! > PIDFILE; wait")
   :cleanup stop-recorded-child!}
  (flow/flow "a command that ignores graceful termination is forcibly stopped with its children"
             [script (flow/get-state :script)
              pid-file (flow/get-state :pid-file)
              outcome (flow/invoke #(timed-out-run script pid-file))]
             (match? {:refusal {:reason :command-timed-out}
                      :within-deadline? true :child-recorded? true :child-exited? true}
                     outcome)))

(defflow unconfirmed-group-stop-is-reported-as-cleanup-failure-flow
  {:init #(executable-script! "fake-pass-cli" "sleep 30")
   :cleanup workspace/delete-workspace!}
  (flow/flow "a timeout whose process group cannot be confirmed stopped is not reported as a clean timeout"
             [script (flow/get-state :script)
              outcome (flow/invoke #(let [started (System/nanoTime)
                                          always-alive (fn [_group-id _wait-ms] true)
                                          runner (process/command-runner! script 300 {:group-alive?! always-alive})
                                          refusal (try (runner
                                                        {:arguments [] :environment {}})
                                                       (catch clojure.lang.ExceptionInfo e (ex-data e)))]
                                      {:refusal refusal
                                       :bounded? (< (/ (- (System/nanoTime) started) 1e6) 5000)}))]
             (match? {:refusal {:reason :cleanup-failed :process-group pos-int?} :bounded? true} outcome)))

(defflow completed-command-leaves-no-process-behind-flow
  {:init #(child-recording-script! "sleep 30 >/dev/null 2>&1 & echo $! > PIDFILE; echo done")
   :cleanup stop-recorded-child!}
  (flow/flow "a command that finishes normally cannot leave a background child running"
             [script (flow/get-state :script)
              pid-file (flow/get-state :pid-file)
              outcome (flow/invoke #(let [result ((process/command-runner! script 5000) {:arguments [] :environment {}})
                                          pid (recorded-pid pid-file)]
                                      {:result result :child-exited? (boolean (and pid (exited-within? pid 0)))}))]
             (match? {:result {:exit 0 :out "done\n"} :child-exited? true} outcome)))

(defflow cleanup-shares-one-bounded-deadline-flow
  {:init #(executable-script! "fake-pass-cli" "sleep 30")
   :cleanup workspace/delete-workspace!}
  (flow/flow "slow group probes cannot stretch cleanup past one shared wait"
             [script (flow/get-state :script)
              outcome (flow/invoke #(let [started (System/nanoTime)
                                          slow-probe (fn [_group-id wait-ms] (Thread/sleep (min wait-ms 1500)) true)
                                          refusal (try ((process/command-runner! script 300 {:group-alive?! slow-probe})
                                                        {:arguments [] :environment {}})
                                                       (catch clojure.lang.ExceptionInfo e (ex-data e)))]
                                      {:refusal refusal
                                       :elapsed-ms (/ (- (System/nanoTime) started) 1e6)}))]
             (match? {:refusal {:reason :cleanup-failed :process-group pos-int?} :elapsed-ms #(< % 2800)} outcome)))

(defflow missing-cleanup-tools-are-reported-as-cleanup-failure-flow
  {:init #(child-recording-script! "sleep 30 & echo $! > PIDFILE; wait")
   :cleanup stop-recorded-child!}
  (flow/flow "kill or pgrep that cannot start leaves cleanup unconfirmed, within the shared deadline"
             [script (flow/get-state :script)
              outcome (flow/invoke #(let [started (System/nanoTime)
                                          refusal (try ((process/command-runner!
                                                         script 300 {:cleanup-tools {:kill "/nonexistent/kill"
                                                                                     :pgrep "/nonexistent/pgrep"}})
                                                        {:arguments [] :environment {}})
                                                       (catch clojure.lang.ExceptionInfo e (ex-data e)))]
                                      {:refusal refusal
                                       :elapsed-ms (/ (- (System/nanoTime) started) 1e6)}))]
             (match? {:refusal {:reason :cleanup-failed :process-group pos-int?} :elapsed-ms #(< % 2800)} outcome)))

(defflow a-cleanup-tool-that-hangs-is-killed-flow
  {:init #(child-recording-script! "trap '' TERM; echo $$ > PIDFILE; exec sleep 30")
   :cleanup stop-recorded-child!}
  (flow/flow "a kill command that never answers is given up on, leaves cleanup unconfirmed and is killed"
             [hanging-kill (flow/get-state :script)
              pid-file (flow/get-state :pid-file)
              started (flow/invoke #(System/nanoTime))
              refusal (flow/invoke #(try ((process/command-runner! "true" 5000 {:cleanup-tools {:kill hanging-kill}
                                                                                :group-alive?! (constantly true)})
                                          {:arguments [] :environment {}})
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))
              elapsed-ms (flow/invoke #(/ (- (System/nanoTime) started) 1e6))
              pid (flow/invoke #(recorded-pid pid-file))
              exited? (flow/invoke #(boolean (and pid (exited-within? pid 1000))))]
             (match? {:refusal {:reason :cleanup-failed} :gave-up-early? true :exited? true}
                     {:refusal refusal :gave-up-early? (< elapsed-ms 15000) :exited? exited?})))
