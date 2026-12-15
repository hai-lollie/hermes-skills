(ns proton-drive.cli-flow-test
  (:require [proton-drive.plugin.cli :as cli]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defflow cli-plan-uses-the-configured-handler-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "proton-cli" (make-array FileAttribute 0)))
                 local-path (str workspace "/invoice.pdf")]
             (spit local-path "abc")
             {:local-path local-path}))}
  (flow/flow "the CLI returns the configured browser upload plan"
             [local-path (flow/get-state :local-path)
              outcome (flow/invoke #(cli/main! {:command :plan
                                                :settings {:root "77_NFe" :override false}
                                                :local-path local-path
                                                :remote-path "2026/health/invoice.pdf"}))]
             (match? {:action :browser-required
                      :local-path local-path
                      :remote-path "77_NFe/2026/health/invoice.pdf"
                      :override false}
                     outcome)))
