(ns proton-drive.config-flow-test
  (:require [proton-drive.plugin.cli :as cli]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defflow explicit-config-loads-and-expands-runtime-paths-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "proton-config" (make-array FileAttribute 0)))
                 config-path (str workspace "/config.edn")
                 local-path (str workspace "/invoice.pdf")]
             (spit config-path (pr-str {:root "CustomRoot" :runtime-dir "${HERMES_HOME}/custom"}))
             (spit local-path "abc")
             {:config-path config-path :local-path local-path}))}
  (flow/flow "an explicit config loads and expands HERMES_HOME"
             [config-path (flow/get-state :config-path)
              local-path (flow/get-state :local-path)
              loaded (flow/invoke #(cli/load-settings! config-path))
              outcome (flow/invoke #(cli/main! {:command :plan
                                                :config config-path
                                                :local-path local-path
                                                :remote-path "2026/health/invoice.pdf"}))]
             (match? {:root "CustomRoot" :runtime-dir (str (System/getProperty "user.home") "/.hermes/custom")}
                     loaded)
             (match? {:action :browser-required :remote-path "CustomRoot/2026/health/invoice.pdf"}
                     outcome)))

(defflow no-config-falls-back-to-the-checked-in-default-flow
  (flow/flow "omitting settings and config uses the checked-in default"
             [outcome (flow/invoke #(cli/main! {:command :list :remote-path "2026"}))]
             (match? {:action :browser-required :operation :list :path "77_NFe/2026"}
                     outcome)))
