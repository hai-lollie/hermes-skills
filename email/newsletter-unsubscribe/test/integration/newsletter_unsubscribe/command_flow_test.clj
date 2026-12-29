(ns newsletter-unsubscribe.command-flow-test
  (:require [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [use-fixtures]]
            [newsletter-unsubscribe.plugin.campaign-store :as store]
            [newsletter-unsubscribe.plugin.cli :as cli]
            [newsletter-unsubscribe.plugin.mail-reader :as mail-reader]
            [newsletter-unsubscribe.workspace :as workspace]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute PosixFilePermissions]))

(use-fixtures :once workspace/delete-workspaces-fixture)

(defn- fixture-provider
  "A command provider answering the synthetic newsletter fixtures through email-reader."
  [project-directory]
  {:type :command
   :mailbox "All Mail"
   :timeout-ms 20000
   :search-command ["bb" "-e" (str "(println (slurp \"" project-directory "/test/fixtures/command-search.json\"))")
                    "{query-terms}" "{page}"]
   :read-command ["bb" "-e" (str "(println (slurp (str \"" project-directory "/test/fixtures/command-message-\""
                                 "(first *command-line-args*) \".json\")))")
                  "{message-id}"]})

(defn- write-workspace!
  "Write newsletter and reader config for a fresh workspace and answer its paths."
  [providers]
  (let [workspace (workspace/workspace! "newsletter-unsubscribe-integration")
        project-directory (System/getProperty "user.dir")
        reader-config (str workspace "/reader/config.edn")
        config-file (str workspace "/config.edn")]
    (io/make-parents reader-config)
    (spit reader-config (pr-str {:providers {:command-test (fixture-provider project-directory)
                                             :assistant {:type :mcp :mailbox "All Mail"}}
                                 :staging-dir (str workspace "/staging")}))
    (spit config-file (pr-str {:schedule {:timezone "America/Sao_Paulo" :weekdays [:monday] :times ["09:00"]}
                               :locale-files [(str project-directory "/src/newsletter_unsubscribe/en_us.edn")
                                              (str project-directory "/src/newsletter_unsubscribe/pt_br.edn")]
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/campaigns.edn")
                               :lookback-days 28
                               :mail {:reader-config reader-config
                                      :providers providers
                                      :query-terms ["unsubscribe" "cancelar inscrição"]
                                      :max-envelopes 500}}))
    {:workspace workspace :config-file config-file :state-file (str workspace "/campaigns.edn")}))

(defn- fetch!
  "Run the fetch command and answer its printed summary."
  [options]
  (edn/read-string (with-out-str (cli/main! (assoc options :command :fetch)))))

(defflow provider-scan-delivery-and-resolution-flow
  (let [{:keys [workspace config-file state-file]} (write-workspace! [:command-test])]
    (flow/flow "mail read through email-reader completes the weekly approval cycle"
               [summary (flow/invoke #(fetch! {:config config-file}))]
               (match? {:messages-written 2 :errors [] :coverage [] :awaiting-staging []} summary)
               (flow/invoke #(cli/main! {:command :scan :config config-file :at "2026-12-14T12:00:00Z"}))
               (match? 1 (count (:pending (store/read-state! state-file))))
               (match? 0 (count (.list (io/file workspace "messages"))))
               [campaign-id (flow/invoke #(-> (store/read-state! state-file) :campaigns keys first))
                delivered-text (flow/invoke #(with-out-str
                                               (cli/main! {:command :deliver :config config-file
                                                           :at "2026-12-14T12:01:00Z"})))]
               (match? true (every? #(str/includes? delivered-text %)
                                    ["First synthetic news" "Segunda notícia sintética" "1a" "1b" campaign-id]))
               (match? 1 (count (:pending (store/read-state! state-file))))
               (flow/invoke #(cli/main! {:command :ack :config config-file
                                         :report-id (get-in (store/read-state! state-file) [:pending :weekly :report-id])
                                         :at "2026-12-14T12:01:30Z"}))
               (match? 0 (count (:pending (store/read-state! state-file))))
               (flow/invoke #(cli/main! {:command :resolve :config config-file
                                         :campaign-id campaign-id :action :unsubscribe
                                         :at "2026-12-14T12:02:00Z"}))
               (match? {:action :unsubscribe}
                       (get-in (store/read-state! state-file) [:resolutions campaign-id]))
               (flow/invoke #(fetch! {:config config-file}))
               (flow/invoke #(cli/main! {:command :scan :config config-file :at "2026-12-21T12:00:00Z"}))
               (match? 0 (count (:campaigns (store/read-state! state-file))))
               (match? 0 (count (:pending (store/read-state! state-file)))))))

(defflow staged-mcp-mail-joins-the-sweep-flow
  (let [{:keys [workspace config-file]} (write-workspace! [:command-test :assistant])
        staged (str workspace "/assistant.staged.json")
        fixture #(json/read-str (slurp (str "test/fixtures/" % ".json")))]
    (flow/flow "staged MCP mail is added to the sweep's messages instead of replacing them"
               [first-run (flow/invoke #(fetch! {:config config-file}))
                _ (flow/invoke #(do (spit staged (json/write-str {:pages [{"envelopes" [{"id" "three"}] "nextPage" nil}]
                                                                   :reads [(assoc (fixture "command-message-one")
                                                                                  "id" "three"
                                                                                  "messageId" "<synthetic-three@example.com>")]}))
                                    (Files/setPosixFilePermissions (.toPath (io/file staged))
                                                                   (PosixFilePermissions/fromString "rw-------"))))
                staged-run (flow/invoke #(fetch! {:config config-file :provider :assistant :staged-file staged}))]
               (match? {:messages-written 2 :awaiting-staging [:assistant]} first-run)
               (match? {:messages-written 1 :errors [] :awaiting-staging []} staged-run)
               (match? 3 (count (.list (io/file workspace "messages"))))
               (match? false (.exists (io/file staged))))))

(defflow fetch-without-providers-reports-it-flow
  (let [{:keys [config-file]} (write-workspace! [])]
    (flow/flow "a sweep with no configured providers is an error, never a silent empty report"
               [summary (flow/invoke #(fetch! {:config config-file}))]
               (match? {:messages-written 0 :errors [{:gap :providers-not-configured}]} summary))))

(defflow only-a-fetch-that-worked-replaces-waiting-mail-flow
  (let [{:keys [workspace config-file]} (write-workspace! [:command-test])
        messages-directory (str workspace "/messages")
        waiting! #(mapv :message-id (store/read-messages! messages-directory))
        fetch-after-waiting! (fn [fetched]
                               (store/write-messages! messages-directory [{:message-id "waiting"}])
                               (with-redefs [mail-reader/fetch-mail! (constantly fetched)]
                                 (fetch! {:config config-file}))
                               (waiting!))
        failed {:gap :search-failed :provider :broken}]
    (flow/flow "mail fetched but not yet scanned stays when nothing could be read"
               (match? ["waiting"] (fetch-after-waiting! {:messages [] :errors [failed]}))
               (match? [] (fetch-after-waiting! {:messages [] :errors []}))
               (match? ["new"] (fetch-after-waiting! {:messages [{:message-id "new"}] :errors []}))
               (match? ["new"] (fetch-after-waiting! {:messages [{:message-id "new"}] :errors [failed]}))
               [unnamed (flow/invoke #(do (spit config-file (pr-str (assoc-in (edn/read-string (slurp config-file))
                                                                              [:mail :providers] [])))
                                          (fetch! {:config config-file})))]
               (match? [{:gap :providers-not-configured}] (:errors unnamed))
               (match? ["new"] (waiting!)))))
