(ns nfe-archiver.ack-cleanup-flow-test
  (:require [clojure.java.io :as io]
            [nfe-archiver.plugin.cli :as cli]
            [nfe-archiver.plugin.state-store :as store]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute PosixFilePermissions]))

(defn- pending-ack-fixture!
  "Create one pending document with a configurable plan destination."
  [prefix plan-directory?]
  (let [workspace (str (Files/createTempDirectory prefix (make-array FileAttribute 0)))
        parent (if plan-directory? workspace (str workspace "/pdf"))
        local-path (str parent "/invoice.pdf")
        state-file (str workspace "/archive.edn")
        settings {:destination {:type :proton-drive :root "77_NFe"}
                  :runtime-dir workspace
                  :state-file state-file
                  :tempfile (str workspace "/archive.edn.tmp")
                  :plan-file (if plan-directory? workspace (str workspace "/pending.edn"))}]
    (.mkdirs (.getParentFile (io/file local-path)))
    (spit local-path "content")
    (let [fingerprint (store/file-sha256! local-path)
          state {:pending {"fiscal-id" {:fiscal-id "fiscal-id"
                                        :local-path local-path
                                        :sha256 fingerprint
                                        :remote-path "77_NFe/invoice.pdf"}}
                 :archived {}}]
      (store/save-state! state-file (:tempfile settings) state)
      {:workspace workspace :settings settings :state-file state-file
       :local-path local-path :fingerprint fingerprint})))

(defflow manual-ack-cleans-up-after-plan-failure-flow
  {:init #(pending-ack-fixture! "nfe-manual-plan-failure" true)}
  (flow/flow "a committed manual acknowledgement cleans up and reports the plan failure"
             [settings (flow/get-state :settings)
              state-file (flow/get-state :state-file)
              local-path (flow/get-state :local-path)
              fingerprint (flow/get-state :fingerprint)
              summary (flow/invoke #(cli/main!
                                     {:command :ack :fiscal-id "fiscal-id"
                                      :sha256 fingerprint :remote-path "77_NFe/invoice.pdf"
                                      :verified-at "2026-12-14T18:00:00-03:00"
                                      :destination-confirmed true :settings settings}))]
             (match? {:pending 0 :archived 1 :plan-error :write-failed} summary)
             (match? {:pending {} :archived {"fiscal-id" {:sha256 fingerprint}}}
                     (store/read-state! state-file))
             (match? false (.exists (io/file local-path)))))

(defflow failed-local-deletion-is-reported-flow
  {:init #(pending-ack-fixture! "nfe-delete-failure" false)}
  (flow/flow "an undeletable archived PDF produces a cleanup error"
             [workspace (flow/get-state :workspace)
              settings (flow/get-state :settings)
              state-file (flow/get-state :state-file)
              local-path (flow/get-state :local-path)
              fingerprint (flow/get-state :fingerprint)
              _ (flow/invoke #(Files/setPosixFilePermissions
                               (.toPath (io/file workspace "pdf"))
                               (PosixFilePermissions/fromString "r-x------")))
              refusal (flow/invoke #(try
                                      (cli/main!
                                       {:command :ack :fiscal-id "fiscal-id"
                                        :sha256 fingerprint :remote-path "77_NFe/invoice.pdf"
                                        :verified-at "2026-12-14T18:00:00-03:00"
                                        :destination-confirmed true :settings settings})
                                      (catch clojure.lang.ExceptionInfo exception
                                        (ex-data exception))))
              _ (flow/invoke #(Files/setPosixFilePermissions
                               (.toPath (io/file workspace "pdf"))
                               (PosixFilePermissions/fromString "rwx------")))]
             (match? {:reason :cleanup-failed} refusal)
             (match? true (.exists (io/file local-path)))
             (match? {:pending {} :archived {"fiscal-id" {:sha256 fingerprint}}}
                     (store/read-state! state-file))))

(defflow cleanup-failure-does-not-stop-the-delivery-batch-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "nfe-cleanup-batch" (make-array FileAttribute 0)))
                 blocked-path (str workspace "/blocked/invoice.pdf")
                 good-path (str workspace "/good.pdf")
                 state-file (str workspace "/archive.edn")
                 settings {:destination {:type :injected :root "77_NFe"}
                           :runtime-dir workspace
                           :state-file state-file
                           :tempfile (str workspace "/archive.edn.tmp")
                           :plan-file workspace}]
             (.mkdirs (.getParentFile (io/file blocked-path)))
             (spit blocked-path "blocked")
             (spit good-path "good")
             (let [state {:pending (array-map
                                    "blocked" {:fiscal-id "blocked" :local-path blocked-path
                                               :sha256 (store/file-sha256! blocked-path)
                                               :remote-path "77_NFe/blocked.pdf"}
                                    "good" {:fiscal-id "good" :local-path good-path
                                            :sha256 (store/file-sha256! good-path)
                                            :remote-path "77_NFe/good.pdf"})
                          :archived {}}]
               (store/save-state! state-file (:tempfile settings) state)
               (Files/setPosixFilePermissions (.toPath (io/file workspace "blocked"))
                                              (PosixFilePermissions/fromString "r-x------"))
               {:workspace workspace :settings settings :state-file state-file
                :blocked-path blocked-path :good-path good-path})))}
  (flow/flow "one failed cleanup remains needs-review while the next document archives"
             [workspace (flow/get-state :workspace)
              settings (flow/get-state :settings)
              state-file (flow/get-state :state-file)
              blocked-path (flow/get-state :blocked-path)
              good-path (flow/get-state :good-path)
              summary (flow/invoke #(cli/main!
                                     {:command :deliver :settings settings
                                      :verified-at "2026-12-14T18:00:00-03:00"
                                      :upload! (fn [_document] {:status :uploaded})
                                      :verify! (fn [_evidence] {:verified true})}))
              _ (flow/invoke #(Files/setPosixFilePermissions
                               (.toPath (io/file workspace "blocked"))
                               (PosixFilePermissions/fromString "rwx------")))]
             (match? {:delivered 2 :browser-required 0 :cleanup-failed 1
                      :cleanup-errors [{:reason :cleanup-failed :local-path blocked-path}]
                      :pending 0 :archived 2}
                     summary)
             (match? true (.exists (io/file blocked-path)))
             (match? false (.exists (io/file good-path)))
             (match? {:pending {} :archived {"blocked" {:fiscal-id "blocked"}
                                             "good" {:fiscal-id "good"}}}
                     (store/read-state! state-file))))
