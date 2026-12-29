(ns package-tracker.command-flow-test
  (:require [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [package-tracker.logic.tracking :as tracking]
            [package-tracker.plugin.cli :as cli]
            [package-tracker.plugin.config :as config]
            [package-tracker.plugin.tracking-store :as store]
            [package-tracker.workspace :as workspace]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute PosixFilePermissions]))

(defn- workspace-state!
  "Flow state holding a fresh integration workspace outside the skill tree."
  []
  {:workspace (workspace/workspace! "package-tracker-integration")})

(defn- cleanup-workspace!
  "Delete the flow's workspace."
  [{:keys [workspace]}]
  (workspace/delete-workspace! workspace))

(defn- fixture-command
  "A command printing one fixture file, ignoring the arguments the reader appends."
  [fixture & arguments]
  (into ["bb" "-e" (str "(println (slurp \"" (System/getProperty "user.dir") "/test/fixtures/" fixture "\"))")]
        arguments))

(def ^:private shop-provider
  {:type :command
   :mailbox "All Mail"
   :timeout-ms 20000
   :search-command (fixture-command "command-search.json" "{query-terms}" "{page}")
   :read-command (fixture-command "command-message.json" "{message-id}")})

(def ^:private failing-provider
  {:type :command
   :mailbox "All Mail"
   :timeout-ms 20000
   :search-command ["bb" "-e" "(System/exit 4)"]
   :read-command ["bb" "-e" "(System/exit 4)"]})

(defn- write-workspace!
  "Write tracker and reader config for the workspace and answer the tracker config file."
  [workspace reader-providers tracker-providers]
  (let [project-directory (System/getProperty "user.dir")
        reader-config (str workspace "/reader/config.edn")
        config-file (str workspace "/config.edn")]
    (io/make-parents reader-config)
    (spit reader-config (pr-str {:providers reader-providers
                                 :himalaya {:command "himalaya" :timeout-ms 10000 :page-size 50}
                                 :staging-dir (str workspace "/staging")}))
    (spit config-file (pr-str {:schedule {:timezone "America/Sao_Paulo" :times ["03:00"]}
                               :alerts {:lead-minutes 2 :quiet-hours {:from "22:00" :to "07:30"}}
                               :locale-files [(str project-directory "/src/package_tracker/en_us.edn")
                                              (str project-directory "/src/package_tracker/pt_br.edn")]
                               :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/tracking.edn")
                               :tempfile (str workspace "/tracking.edn.tmp")
                               :lookup-log (str workspace "/lookups.json")
                               :mail {:reader-config reader-config
                                      :providers tracker-providers
                                      :lookback-days 45
                                      :query-terms ["tracking" "pedido enviado"]
                                      :max-envelopes 50}}))
    config-file))

(defn- fetch!
  "Run the fetch command and answer its printed summary and raw output."
  [options]
  (let [out (java.io.StringWriter.)]
    (binding [*out* out]
      (cli/main! (assoc options :command :fetch)))
    {:summary (edn/read-string (str out)) :printed (str out)}))

(defn- written-messages
  "The normalized mail files fetch wrote, decoded."
  [workspace]
  (mapv #(json/read-str (slurp %) :key-fn keyword)
        (filter #(.isFile %) (file-seq (io/file workspace "messages")))))

(defflow reader-mail-scan-and-pulse-acknowledgement-flow
  {:init workspace-state! :cleanup cleanup-workspace!}
  (flow/flow "mail read through email-reader completes a deduplicated tracking cycle"
             [workspace (flow/get-state :workspace)
              :let [config-file (write-workspace! workspace {:shop shop-provider} [:shop])
                    state-file (str workspace "/tracking.edn")
                    shipment-id "tracking:AB123456789CD"]
              _ (flow/invoke #(fetch! {:config config-file}))
              _ (flow/invoke #(cli/main! {:command :scan :config config-file :at "2026-12-12T12:00:00Z"}))]
             (match? 1 (flow/invoke #(count (:pending (store/read-state! state-file)))))
             (match? 0 (flow/invoke #(count (.list (io/file workspace "messages")))))
             (flow/invoke #(cli/main! {:command :ack :config config-file :shipment-id shipment-id
                                       :pulse-id "pulse-integration-1"
                                       :news-id (:news-id (tracking/reminder (store/read-state! state-file) shipment-id)) :comes-at "2026-12-15"
                                       :at "2026-12-12T12:01:00Z"}))
             (match? {:shipments {shipment-id {:last-pulse {:id "pulse-integration-1"}}}
                      :pending {}}
                     (flow/invoke #(store/read-state! state-file)))
             (flow/invoke #(fetch! {:config config-file}))
             (flow/invoke #(cli/main! {:command :scan :config config-file :at "2026-12-12T15:00:00Z"}))
             (match? {} (flow/invoke #(:pending (store/read-state! state-file))))))

(defflow scan-consolidates-legacy-duplicate-shipments-flow
  {:init workspace-state! :cleanup cleanup-workspace!}
  (flow/flow "a durable scan merges exact legacy duplicates and keeps their Pulse acknowledgement"
             [workspace (flow/get-state :workspace)
              :let [config-file (write-workspace! workspace {:shop shop-provider} [:shop])
                    state-file (str workspace "/tracking.edn")
                    tempfile (str workspace "/tracking.edn.tmp")
                    locales (config/load-locales! (config/load-config! config-file))
                    shipped-message {:provider :shop
                                     :mailbox "All Mail"
                                     :message-id "rfc-command-1"
                                     :subject "Bookstore: Shipping Confirmation"
                                     :sent-at "2026-12-12T09:00:00Z"
                                     :from {:name "Bookstore" :email "orders@example.test"}
                                     :body "Your order shipped. Tracking number: AB123456789CD. Order Number: B-1001. Estimated delivery: December 15, 2026"}
                    order-message (assoc shipped-message
                                         :message-id "synthetic-integration-order-first"
                                         :subject "Order #B-1001 confirmed"
                                         :body "Thank you for your order!"
                                         :sent-at "2026-12-12T08:00:00Z")
                    order-state (tracking/record-messages locales {} [order-message] "2026-12-12T10:00:00Z")
                    shipment-id "tracking:AB123456789CD"
                    tracking-state (tracking/record-messages locales {} [shipped-message] "2026-12-12T12:00:00Z")
                    acknowledged (tracking/acknowledge-pulse tracking-state shipment-id
                                                             {:id "pulse-legacy-integration" :comes-at "2026-12-15"}
                                                             "2026-12-12T12:01:00Z" "UTC")
                    legacy-state {:version 1
                                  :shipments (merge (:shipments order-state) (:shipments acknowledged))
                                  :pending (:pending order-state)}]
              _ (flow/invoke #(store/save-state! state-file tempfile legacy-state))
              _ (flow/invoke #(fetch! {:config config-file}))
              _ (flow/invoke #(cli/main! {:command :scan :config config-file :at "2026-12-12T15:00:00Z"}))
              consolidated (flow/invoke #(store/read-state! state-file))]
             (match? 1 (count (:shipments consolidated)))
             (match? {:shipments {shipment-id {:shipment {:order-id "B-1001"
                                                          :tracking-code "AB123456789CD"
                                                          :status :shipped}
                                               :last-pulse {:id "pulse-legacy-integration"}}}
                      :pending {}}
                     consolidated)))

(defflow confirm-delivery-survives-a-rescan-flow
  {:init workspace-state! :cleanup cleanup-workspace!}
  (flow/flow "a user-confirmed delivery clears its reminder and stays delivered when old mail is scanned again"
             [workspace (flow/get-state :workspace)
              :let [config-file (write-workspace! workspace {:shop shop-provider} [:shop])
                    state-file (str workspace "/tracking.edn")
                    shipment-id "tracking:AB123456789CD"]
              _ (flow/invoke #(fetch! {:config config-file}))
              _ (flow/invoke #(cli/main! {:command :scan :config config-file :at "2026-12-12T12:00:00Z"}))
              printed (flow/invoke #(with-out-str
                                      (cli/main! {:command :confirm-delivery :config config-file
                                                  :shipment-id shipment-id :at "2026-12-13T09:00:00Z"})))]
             (match? {:confirmed shipment-id :status :delivered :pending 0} (edn/read-string printed))
             (match? {:shipments {shipment-id {:shipment {:status :delivered
                                                          :status-source :user-confirmed
                                                          :status-confirmed-at "2026-12-13T09:00:00Z"}}}
                      :pending {}}
                     (flow/invoke #(store/read-state! state-file)))
             (flow/invoke #(fetch! {:config config-file}))
             (flow/invoke #(cli/main! {:command :scan :config config-file :at "2026-12-13T10:00:00Z"}))
             (match? {:shipments {shipment-id {:shipment {:status :delivered :status-source :user-confirmed}}}
                      :pending {}}
                     (flow/invoke #(store/read-state! state-file)))))

(defflow confirm-delivery-refuses-an-unknown-shipment-flow
  {:init workspace-state! :cleanup cleanup-workspace!}
  (flow/flow "confirming a shipment that is not tracked fails and leaves state untouched"
             [workspace (flow/get-state :workspace)
              :let [config-file (write-workspace! workspace {:shop shop-provider} [:shop])
                    state-file (str workspace "/tracking.edn")]
              _ (flow/invoke #(fetch! {:config config-file}))
              _ (flow/invoke #(cli/main! {:command :scan :config config-file :at "2026-12-12T12:00:00Z"}))
              before (flow/invoke #(store/read-state! state-file))
              failure (flow/invoke #(try
                                      (with-out-str (cli/main! {:command :confirm-delivery :config config-file
                                                                :shipment-id "tracking:XX000000000XX"}))
                                      nil
                                      (catch clojure.lang.ExceptionInfo failure (ex-message failure))))]
             (match? "No shipment matches the supplied ID" failure)
             (match? before (flow/invoke #(store/read-state! state-file)))))

(defn- printed-edn!
  "Run one command and read the EDN it prints."
  [options]
  (edn/read-string (with-out-str (cli/main! options))))

(defflow carrier-page-raises-one-timed-out-for-delivery-alert-flow
  {:init workspace-state! :cleanup cleanup-workspace!}
  (flow/flow "a parcel seen out for delivery on its carrier page is alerted once, at a waking hour"
             [workspace (flow/get-state :workspace)
              :let [config-file (write-workspace! workspace {:shop shop-provider} [:shop])
                    shipment-id "tracking:AB123456789CD"
                    tracker! (fn [command at & {:as options}]
                               (printed-edn! (merge {:command command :config config-file :at at} options)))]
              _ (flow/invoke #(fetch! {:config config-file}))
              _ (flow/invoke #(tracker! :scan "2026-12-12T12:00:00Z"))
              before (flow/invoke #(tracker! :alerts "2026-12-12T12:00:00Z"))
              confirmed (flow/invoke #(tracker! :confirm-out-for-delivery "2026-12-15T06:10:00Z" :shipment-id shipment-id))
              at-night (flow/invoke #(tracker! :alerts "2026-12-15T06:11:00Z"))
              by-day (flow/invoke #(tracker! :alerts "2026-12-15T13:11:00Z"))
              _ (flow/invoke #(tracker! :ack "2026-12-15T13:12:00Z" :shipment-id shipment-id :pulse-id "pulse-1"
                                        :news-id (:news-id (first by-day))))
              repeated (flow/invoke #(tracker! :confirm-out-for-delivery "2026-12-15T18:00:00Z" :shipment-id shipment-id))
              after (flow/invoke #(tracker! :alerts "2026-12-15T18:00:00Z"))]
             (match? [] before)
             (match? {:confirmed shipment-id :alerts 1} confirmed)
             (match? [{:shipment-id shipment-id :when "2026-12-15T07:30"
                       :what "Bookstore order B-1001: Out for delivery. Tracking: AB123456789CD. Estimated delivery: 2026-12-15."}]
                     at-night)
             (match? [{:shipment-id shipment-id :when "2026-12-15T10:13"}] by-day)
             (match? {:confirmed shipment-id :alerts 0} repeated)
             (match? [] after)))

(defflow fetch-writes-only-tracking-fields-flow
  {:init workspace-state! :cleanup cleanup-workspace!}
  (flow/flow "fetch writes normalized mail and prints counts only"
             [workspace (flow/get-state :workspace)
              :let [config-file (write-workspace! workspace {:shop shop-provider} [:shop])]
              {:keys [summary printed]} (flow/invoke #(fetch! {:config config-file}))]
             (match? {:messages-written 1 :errors [] :coverage [] :awaiting-staging []} summary)
             (match? false (str/includes? printed "Tracking number"))
             (match? [{:provider "shop"
                       :mailbox "All Mail"
                       :message-id "rfc-command-1"
                       :sent-at "2026-12-12T09:00:00Z"
                       :from {:name "Bookstore" :email "orders@example.test"}
                       :subject "Bookstore: Shipping Confirmation"
                       :body "Your order shipped. Tracking number: AB123456789CD. Order Number: B-1001. Estimated delivery: December 15, 2026"}]
                     (flow/invoke #(written-messages workspace)))))

(defn- proton-mailbox!
  "Write synthetic mails to the workspace and answer a provider that searches them like Proton Mail."
  [workspace mails]
  (let [mails-file (str workspace "/mailbox.json")
        command ["bb" (str (System/getProperty "user.dir") "/test/fixtures/proton_mailbox.clj") mails-file]]
    (spit mails-file (json/write-str (map-indexed (fn [index [subject text]]
                                                    {:id (str "mail-" index)
                                                     :messageId (str "<mail-" index "@example.test>")
                                                     :subject subject
                                                     :text text
                                                     :date "2026-12-12T09:00:00Z"
                                                     :from [{:name "Bookstore" :email "orders@example.test"}]})
                                                  mails)))
    {:type :command
     :mailbox "All Mail"
     :timeout-ms 20000
     :search-command (conj command "search" "{query-terms}" "{page}")
     :read-command (conj command "read" "{message-id}")}))

(defflow shipped-search-lists-delivery-mail-in-every-language-flow
  {:init workspace-state! :cleanup cleanup-workspace!}
  (flow/flow "the shipped search terms list delivery mail that phrases and accented words miss"
             [workspace (flow/get-state :workspace)
              :let [shipped (edn/read-string (slurp "config.edn"))
                    provider (proton-mailbox! workspace [["Atualização" "Seu pedido foi entregue."]
                                                         ["Atualização" "Seu pacote está em rota de entrega."]
                                                         ["Actualización" "Tu paquete ha sido entregado."]
                                                         ["Mise à jour" "Votre colis a été livré."]
                                                         ["Für Sie" "Ihr Paket wurde zugestellt."]
                                                         ["Novità" "Il tuo pacco è stato consegnato."]
                                                         ["Café Bookstore" "Your parcel is out for delivery."]
                                                         ["Café Bookstore" "Your package was delivered."]
                                                         ["Café Bookstore" "Três livros novos esta semana."]])
                    config-file (write-workspace! workspace {:shop provider} [:shop])
                    _ (spit config-file (pr-str (-> (edn/read-string (slurp config-file))
                                                    (assoc-in [:mail :query-terms] (get-in shipped [:mail :query-terms]))
                                                    (assoc :locale-files (mapv #(.getAbsolutePath (io/file %))
                                                                               (:locale-files shipped))))))]
              {:keys [summary]} (flow/invoke #(fetch! {:config config-file}))
              _ (flow/invoke #(cli/main! {:command :scan :config config-file :at "2026-12-12T12:00:00Z"}))]
             (match? {:messages-written 8 :errors []} summary)
             (match? {:delivered 6 :out-for-delivery 2}
                     (flow/invoke #(frequencies (map (comp :status :shipment val)
                                                     (:shipments (store/read-state! (str workspace "/tracking.edn")))))))))

(defflow failing-provider-does-not-hide-others-flow
  {:init workspace-state! :cleanup cleanup-workspace!}
  (flow/flow "a provider that fails is an error and the other providers still deliver mail"
             [workspace (flow/get-state :workspace)
              :let [config-file (write-workspace! workspace {:broken failing-provider :shop shop-provider}
                                                  [:broken :shop :unconfigured])]
              {:keys [summary]} (flow/invoke #(fetch! {:config config-file}))]
             (match? {:messages-written 1
                      :errors [{:provider :broken :gap :search-failed :error "Mail command failed"}
                               {:provider :unconfigured :gap :search-failed
                                :error "Mail provider is not configured"}]}
                     summary)))

(defflow mcp-provider-waits-for-staged-mail-flow
  {:init workspace-state! :cleanup cleanup-workspace!}
  (flow/flow "an MCP provider is listed for staging, then read from its private staged file"
             [workspace (flow/get-state :workspace)
              :let [config-file (write-workspace! workspace {:assistant {:type :mcp :mailbox "All Mail"}} [:assistant])
                    staged (str workspace "/assistant.staged.json")]
              first-run (flow/invoke #(fetch! {:config config-file}))
              _ (flow/invoke #(do (spit staged (json/write-str
                                                {:pages [(json/read-str (slurp "test/fixtures/command-search.json"))]
                                                 :reads [(json/read-str (slurp "test/fixtures/command-message.json"))]}))
                                  (Files/setPosixFilePermissions (.toPath (io/file staged))
                                                                 (PosixFilePermissions/fromString "rw-------"))))
              staged-run (flow/invoke #(fetch! {:config config-file :provider :assistant :staged-file staged}))]
             (match? {:messages-written 0 :errors [] :awaiting-staging [:assistant]} (:summary first-run))
             (match? {:messages-written 1 :errors [] :awaiting-staging []} (:summary staged-run))
             (match? false (flow/invoke #(.exists (io/file staged))))))

(defflow staged-mail-survives-a-busy-tracker-flow
  {:init workspace-state! :cleanup cleanup-workspace!}
  (flow/flow "a fetch refused as busy leaves the staged file, so the same fetch works afterwards"
             [workspace (flow/get-state :workspace)
              :let [config-file (write-workspace! workspace {:assistant {:type :mcp :mailbox "All Mail"}} [:assistant])
                    staged (str workspace "/assistant.staged.json")
                    fetch-staged! #(fetch! {:config config-file :provider :assistant :staged-file staged
                                            :lock-wait-ms 60})]
              _ (flow/invoke #(do (spit staged (json/write-str
                                                {:pages [(json/read-str (slurp "test/fixtures/command-search.json"))]
                                                 :reads [(json/read-str (slurp "test/fixtures/command-message.json"))]}))
                                  (Files/setPosixFilePermissions (.toPath (io/file staged))
                                                                 (PosixFilePermissions/fromString "rw-------"))))
              busy (flow/invoke #(store/with-lock! (str workspace "/tracking.edn") 1000
                                   (fn [] (try (fetch-staged!)
                                               (catch clojure.lang.ExceptionInfo refused (:reason (ex-data refused)))))))
              kept? (flow/invoke #(.exists (io/file staged)))
              retried (flow/invoke fetch-staged!)]
             (match? :tracker-busy busy)
             (match? true kept?)
             (match? {:messages-written 1 :errors []} (:summary retried))))

(defflow fetch-without-providers-is-an-error-flow
  {:init workspace-state! :cleanup cleanup-workspace!}
  (flow/flow "a sweep with no configured providers reports it instead of finishing silently"
             [workspace (flow/get-state :workspace)
              :let [config-file (write-workspace! workspace {:shop shop-provider} [])]
              {:keys [summary]} (flow/invoke #(fetch! {:config config-file}))]
             (match? {:messages-written 0 :errors [{:gap :providers-not-configured}]} summary)))
