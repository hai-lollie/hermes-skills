(ns package-tracker.scheduler-delivery-flow-test
  (:require [clojure.test :refer [use-fixtures]]
            [package-tracker.plugin.cli :as cli]
            [package-tracker.plugin.tracking-store :as store]
            [package-tracker.workspace :as workspace]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]]))

(use-fixtures :once workspace/delete-workspaces-fixture)

(defn- temporary-directory!
  "Create an isolated workspace for the scheduler delivery flow."
  []
  (workspace/workspace! "package-tracker-delivery"))

(defflow scheduler-plugin-delivers-and-acknowledges-pending-reminder-flow
  (flow/flow "main injects scheduler chat when no Pulse effect is supplied"
             (let [workspace (temporary-directory!)
                   state-file (str workspace "/tracking.edn")
                   config-file (str workspace "/config.edn")
                   shipment-id "tracking:AB123456789CD"
                   reminder {:shipment-id shipment-id
                             :fingerprint {:tracking-code "AB123456789CD"}
                             :what "Bookstore: Shipped. Tracking: AB123456789CD."
                             :created-at "2026-12-12T12:00:00Z"}
                   initial-state {:version 1
                                  :shipments {shipment-id {:fingerprint (:fingerprint reminder)}}
                                  :pending {shipment-id reminder}}
                   published (atom [])
                   settings {:schedule {:timezone "America/Sao_Paulo" :times ["03:00"]}
                             :locale-files []
                             :messages-dir (str workspace "/messages")
                             :state-file state-file
                             :tempfile (str workspace "/tracking.edn.tmp")}]
               (spit config-file (pr-str settings))
               (store/save-state! state-file (:tempfile settings) initial-state)
               (cli/main! {:command :deliver
                           :config config-file
                           :at "2026-12-12T12:01:00Z"
                           :scheduler-publish! #(swap! published conj %)})
               (match? ["Bookstore: Shipped. Tracking: AB123456789CD."] @published)
               (match? {:shipments {shipment-id {:last-pulse {:adapter :default-scheduler}}}
                        :pending {}}
                       (store/read-state! state-file)))))

(defflow conduit-plugin-delivers-and-acknowledges-pending-reminder-flow
  (flow/flow "main injects Conduit when a Pulse effect is supplied"
             (let [workspace (temporary-directory!)
                   state-file (str workspace "/tracking.edn")
                   config-file (str workspace "/config.edn")
                   shipment-id "tracking:AB123456789CD"
                   reminder {:shipment-id shipment-id
                             :fingerprint {:tracking-code "AB123456789CD"}
                             :what "Bookstore: Shipped. Tracking: AB123456789CD."
                             :created-at "2026-12-12T12:00:00Z"}
                   initial-state {:version 1
                                  :shipments {shipment-id {:fingerprint (:fingerprint reminder)}}
                                  :pending {shipment-id reminder}}
                   requests (atom [])
                   settings {:schedule {:timezone "America/Sao_Paulo" :times ["03:00"]}
                             :locale-files []
                             :messages-dir (str workspace "/messages")
                             :state-file state-file
                             :tempfile (str workspace "/tracking.edn.tmp")}]
               (spit config-file (pr-str settings))
               (store/save-state! state-file (:tempfile settings) initial-state)
               (cli/main! {:command :deliver
                           :config config-file
                           :at "2026-12-12T12:01:00Z"
                           :pulse-add! (fn [request]
                                         (swap! requests conj request)
                                         {:id 77 :comes-at "2026-12-15"})})
               (match? [{:what "Bookstore: Shipped. Tracking: AB123456789CD."}] @requests)
               (match? {:shipments {shipment-id {:last-pulse {:id 77 :adapter :hermes-conduit}}}
                        :pending {}}
                       (store/read-state! state-file)))))
