(ns proton-pass.process-flow-test
  (:require [clojure.java.io :as io]
            [proton-pass.plugin.process :as process]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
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

(defflow command-runner-stops-a-stalled-command-flow
  {:init #(executable-script! "stalled-pass-cli" "sleep 30")}
  (flow/flow "a command past its deadline is stopped and refused"
             [script (flow/get-state :script)
              outcome (flow/invoke #(let [started (System/nanoTime)
                                          refusal (try ((process/command-runner! script 300)
                                                        {:arguments [] :environment {}})
                                                       (catch clojure.lang.ExceptionInfo e (ex-data e)))]
                                      {:refusal refusal
                                       :fast? (< (/ (- (System/nanoTime) started) 1e6) 5000)}))]
             (match? {:refusal {:reason :command-timed-out} :fast? true} outcome)))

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
