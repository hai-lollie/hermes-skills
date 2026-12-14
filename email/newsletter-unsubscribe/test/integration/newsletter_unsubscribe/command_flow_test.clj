(ns newsletter-unsubscribe.command-flow-test
  (:require [clojure.string :as str]
            [newsletter-unsubscribe.plugin.campaign-store :as store]
            [newsletter-unsubscribe.plugin.cli :as cli]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- temporary-directory!
  "Create an isolated integration workspace outside the skill tree."
  []
  (str (Files/createTempDirectory "newsletter-unsubscribe-integration" (make-array FileAttribute 0))))

(defflow provider-scan-delivery-and-resolution-flow
  (flow/flow "a synthetic provider completes the weekly approval cycle"
             (let [workspace (temporary-directory!)
                   messages-directory (str workspace "/messages")
                   state-file (str workspace "/campaigns.edn")
                   providers-file (str workspace "/providers.edn")
                   config-file (str workspace "/config.edn")
                   project-directory (System/getProperty "user.dir")
                   settings {:schedule {:timezone "America/Sao_Paulo" :weekdays [:monday] :times ["09:00"]}
                             :locale-files [(str project-directory "/src/newsletter_unsubscribe/en_us.edn")
                                            (str project-directory "/src/newsletter_unsubscribe/pt_br.edn")]
                             :messages-dir messages-directory
                             :state-file state-file}
                   provider-config {:providers [{:id :command-test
                                                 :type :command
                                                 :mailbox "All Mail"
                                                 :search-command ["bb" "-e"
                                                                  (str "(println (slurp \"" project-directory
                                                                       "/test/fixtures/command-search.json\"))")]
                                                 :read-command ["bb" "-e"
                                                                (str "(println (slurp (str \"" project-directory
                                                                     "/test/fixtures/command-message-\""
                                                                     "(first *command-line-args*) \".json\")))")
                                                                "{message-id}"]}]}
                   delivered-text (atom nil)
                   campaign-id (atom nil)]
               (spit providers-file (pr-str provider-config))
               (spit config-file (pr-str settings))
               (cli/main! {:command :fetch :config config-file :providers providers-file})
               (cli/main! {:command :scan :config config-file :at "2026-12-14T12:00:00Z"})
               (match? 1 (count (:pending (store/read-state! state-file))))
               (match? 0 (count (.list (java.io.File. messages-directory))))
               (reset! campaign-id (-> (store/read-state! state-file) :campaigns keys first))
               (reset! delivered-text (with-out-str
                                        (cli/main! {:command :deliver :config config-file
                                                    :at "2026-12-14T12:01:00Z"})))
               (match? true (every? #(str/includes? @delivered-text %)
                                    ["First synthetic news" "Segunda notícia sintética" "1a" "1b"
                                     @campaign-id]))
               (match? 1 (count (:pending (store/read-state! state-file))))
               (cli/main! {:command :ack :config config-file
                           :report-id (get-in (store/read-state! state-file) [:pending :weekly :report-id])
                           :at "2026-12-14T12:01:30Z"})
               (match? {} (:pending (store/read-state! state-file)))
               (cli/main! {:command :resolve :config config-file
                           :campaign-id @campaign-id :action :unsubscribe
                           :at "2026-12-14T12:02:00Z"})
               (match? {:action :unsubscribe}
                       (get-in (store/read-state! state-file) [:resolutions @campaign-id]))
               (cli/main! {:command :fetch :config config-file :providers providers-file})
               (cli/main! {:command :scan :config config-file :at "2026-12-21T12:00:00Z"})
               (match? {:campaigns {} :pending {}} (store/read-state! state-file)))))
