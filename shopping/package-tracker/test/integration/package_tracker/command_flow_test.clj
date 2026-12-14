(ns package-tracker.command-flow-test
  (:require [package-tracker.plugin.cli :as cli]
            [package-tracker.plugin.tracking-store :as store]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- temporary-directory!
  "Create an isolated integration workspace outside the skill tree."
  []
  (str (Files/createTempDirectory "package-tracker-integration" (make-array FileAttribute 0))))

(defflow command-provider-scan-and-pulse-acknowledgement-flow
  (flow/flow "a command provider completes a deduplicated tracking cycle"
             (let [workspace (temporary-directory!)
                   messages-directory (str workspace "/messages")
                   state-file (str workspace "/tracking.edn")
                   tempfile (str workspace "/tracking.edn.tmp")
                   providers-file (str workspace "/providers.edn")
                   config-file (str workspace "/config.edn")
                   project-directory (System/getProperty "user.dir")
                   locale-files [(str project-directory "/src/package_tracker/en_us.edn")
                                 (str project-directory "/src/package_tracker/pt_br.edn")]
                   settings {:schedule {:timezone "America/Sao_Paulo" :times ["03:00"]}
                             :locale-files locale-files
                             :messages-dir messages-directory
                             :state-file state-file
                             :tempfile tempfile}
                   provider-config {:providers [{:id :command-test
                                                 :type :command
                                                 :mailbox "All Mail"
                                                 :search-command ["bb" "-e"
                                                                  (str "(println (slurp \"" project-directory
                                                                       "/test/fixtures/command-search.json\"))")]
                                                 :read-command ["bb" "-e"
                                                                (str "(println (slurp \"" project-directory
                                                                     "/test/fixtures/command-message.json\"))")
                                                                "{message-id}"]}]}
                   shipment-id "tracking:AB123456789CD"]
               (spit providers-file (pr-str provider-config))
               (spit config-file (pr-str settings))
               (cli/main! {:command :fetch :config config-file :providers providers-file})
               (cli/main! {:command :scan :config config-file :at "2026-12-12T12:00:00Z"})
               (match? 1 (count (:pending (store/read-state! state-file))))
               (match? 0 (count (.list (java.io.File. messages-directory))))
               (cli/main! {:command :ack :config config-file :shipment-id shipment-id
                          :pulse-id "pulse-integration-1" :comes-at "2026-12-15"
                          :at "2026-12-12T12:01:00Z"})
               (match? {:shipments {shipment-id {:last-pulse {:id "pulse-integration-1"}}}
                        :pending {}}
                       (store/read-state! state-file))
               (cli/main! {:command :fetch :config config-file :providers providers-file})
               (cli/main! {:command :scan :config config-file :at "2026-12-12T15:00:00Z"})
               (match? {} (:pending (store/read-state! state-file))))))
