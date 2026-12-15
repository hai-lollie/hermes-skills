(ns proton-drive.process-flow-test
  (:require [clojure.java.io :as io]
            [proton-drive.plugin.process :as process]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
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

(defflow stalled-command-is-stopped-flow
  {:init #(executable-script! "sleep 30")}
  (flow/flow "a stalled Drive command is stopped at its deadline"
             [script (flow/get-state :script)
              refusal (flow/invoke #(try ((process/command-runner! script 300) {:arguments [] :environment {}})
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
             (match? {:reason :command-timed-out} refusal)))
