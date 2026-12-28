(ns proton-drive.handler-flow-test
  (:require [clojure.java.io :as io]
            [clojure.set :as set]
            [proton-drive.plugin.handler :as drive]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defflow override-false-never-invokes-storage-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "proton-drive" (make-array FileAttribute 0)))
                 local-path (str workspace "/invoice.pdf")]
             (spit local-path "abc")
             {:workspace workspace :local-path local-path}))}
  (flow/flow "an existing remote file is ignored without invoking storage"
             [local-path (flow/get-state :local-path)
              store-calls (flow/invoke #(atom 0))
              effects (flow/return
                       {:remote-metadata! (fn [_remote-path]
                                            {:exists? true :sha256 "remote-hash"})
                        :store! (fn [_local-path _remote-path]
                                  (swap! store-calls inc))})
              handler (flow/return (drive/handler {:root "Invoices" :override false} effects))
              outcome (flow/invoke #(drive/upload-file! handler local-path "2026/shopping/invoice.pdf"))]
             (match? {:action :ignore :reason :override-disabled
                      :local-sha256 "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"}
                     outcome)
             (match? 0 @store-calls)))

(defflow default-override-is-false-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "proton-default" (make-array FileAttribute 0)))
                 local-path (str workspace "/invoice.pdf")]
             (spit local-path "abc")
             {:local-path local-path}))}
  (flow/flow "the handler defaults to ignoring an existing remote file"
             [local-path (flow/get-state :local-path)
              store-calls (flow/invoke #(atom 0))
              effects (flow/return
                       {:remote-metadata! (fn [_remote-path]
                                            {:exists? true :sha256 "different-hash"})
                        :store! (fn [_local-path _remote-path]
                                  (swap! store-calls inc))})
              handler (flow/return (drive/handler {:root "Invoices"} effects))
              outcome (flow/invoke #(drive/upload-file! handler local-path "2026/health/invoice.pdf"))]
             (match? {:action :ignore :reason :override-disabled} outcome)
             (match? 0 @store-calls)))

(defflow override-true-stores-different-content-after-folder-creation-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "proton-drive-store" (make-array FileAttribute 0)))
                 local-path (str workspace "/invoice.pdf")]
             (spit local-path "abc")
             {:local-path local-path}))}
  (flow/flow "different content is stored after its parent folders are ensured"
             [local-path (flow/get-state :local-path)
              events (flow/invoke #(atom []))
              effects (flow/return
                       {:remote-metadata! (fn [_remote-path]
                                            {:exists? true :sha256 "different-hash"})
                        :ensure-folders! (fn [folder-path]
                                           (swap! events conj [:ensure folder-path]))
                        :store! (fn [source-path remote-path]
                                  (swap! events conj [:store source-path remote-path])
                                  {:exists? true :size 3})})
              handler (flow/return (drive/handler {:root "Invoices" :override true} effects))
              outcome (flow/invoke #(drive/upload-file! handler local-path "2026/shopping/invoice.pdf"))]
             (match? {:action :store :stored {:exists? true :size 3}} outcome)
             (match? [[:ensure "Invoices/2026/shopping"]
                      [:store #(and (not= local-path %) (.endsWith ^String % "/invoice.pdf"))
                       "Invoices/2026/shopping/invoice.pdf"]]
                     @events)))

(defflow list-files-uses-the-configured-root-flow
  (flow/flow "folder listing returns the injected browser's file metadata"
             [folder-argument (flow/invoke #(atom nil))
              effects (flow/return
                       {:list-files! (fn [folder-path]
                                       (reset! folder-argument folder-path)
                                       [{:name "invoice.pdf" :size 3 :sha256 "hash"}])})
              handler (flow/return (drive/handler {:root "Invoices"} effects))
              files (flow/invoke #(drive/list-files! handler "2026/shopping"))]
             (match? [{:name "invoice.pdf" :size 3 :sha256 "hash"}] files)
             (match? "Invoices/2026/shopping" @folder-argument)))

(defflow ensure-folder-creates-or-reuses-a-folder-flow
  (flow/flow "folder creation uses the configured root"
             [folder-argument (flow/invoke #(atom nil))
              effects (flow/return
                       {:ensure-folders! (fn [folder-path]
                                           (reset! folder-argument folder-path)
                                           {:action :created-or-present})})
              handler (flow/return (drive/handler {:root "Invoices"} effects))
              outcome (flow/invoke #(drive/ensure-folder! handler "2026/health"))]
             (match? {:action :created-or-present} outcome)
             (match? "Invoices/2026/health" @folder-argument)))

(defflow file-metadata-uses-the-full-remote-path-flow
  (flow/flow "remote metadata includes existence and checksum evidence"
             [path-argument (flow/invoke #(atom nil))
              effects (flow/return
                       {:remote-metadata! (fn [remote-path]
                                            (reset! path-argument remote-path)
                                            {:exists? true :size 3 :sha256 "hash"})})
              handler (flow/return (drive/handler {:root "Invoices"} effects))
              metadata (flow/invoke #(drive/file-metadata! handler "2026/health/invoice.pdf"))]
             (match? {:exists? true :size 3 :sha256 "hash"} metadata)
             (match? "Invoices/2026/health/invoice.pdf" @path-argument)))

(defflow download-verifies-the-downloaded-checksum-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "proton-download" (make-array FileAttribute 0)))
                 source-path (str workspace "/source.pdf")]
             (spit source-path "abc")
             {:workspace workspace :source-path source-path}))}
  (flow/flow "a downloaded file receives a local SHA-256 fingerprint"
             [workspace (flow/get-state :workspace)
              source-path (flow/get-state :source-path)
              destination (flow/return (str workspace "/downloaded.pdf"))
              remote-argument (flow/invoke #(atom nil))
              effects (flow/return
                       {:download! (fn [remote-path local-path]
                                     (reset! remote-argument remote-path)
                                     (spit local-path (slurp source-path))
                                     local-path)})
              handler (flow/return (drive/handler {:root "Invoices"} effects))
              outcome (flow/invoke #(drive/download-file! handler "2026/health/invoice.pdf" destination))]
             (match? {:local-path destination
                      :sha256 "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"}
                     outcome)
             (match? "Invoices/2026/health/invoice.pdf" @remote-argument)))

(defflow configuration-only-handler-returns-a-browser-plan-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "proton-plan" (make-array FileAttribute 0)))
                 local-path (str workspace "/invoice.pdf")]
             (spit local-path "abc")
             {:local-path local-path}))}
  (flow/flow "configuration alone produces an explicit browser upload plan"
             [local-path (flow/get-state :local-path)
              handler (flow/return (drive/handler {:root "Invoices" :override true} {}))
              outcome (flow/invoke #(drive/upload-file! handler local-path "2026/health/invoice.pdf"))]
             (match? {:action :browser-required
                      :local-path local-path
                      :remote-path "Invoices/2026/health/invoice.pdf"
                      :local-sha256 "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
                      :override true}
                     outcome)))

(defflow handler-without-a-root-is-refused-flow
  (flow/flow "a handler never falls back to a built-in Drive folder"
             [refusal (flow/invoke #(try (drive/handler {:override false} {})
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
             (match? {:reason :missing-root} refusal)))

(defflow upload-stores-the-exact-bytes-that-were-fingerprinted-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "proton-drive-store" (make-array FileAttribute 0)))
                 local-path (str workspace "/invoice.pdf")]
             (spit local-path "abc")
             {:local-path local-path}))}
  (flow/flow "a local file changed after hashing cannot reach Drive under the earlier checksum"
             [local-path (flow/get-state :local-path)
              stored (flow/invoke #(atom nil))
              outcome (flow/invoke
                       #(drive/upload-file!
                         (drive/handler {:root "Invoices" :override false}
                                        {:remote-metadata! (fn [_remote-path]
                                                             (spit local-path "xyz")
                                                             {:exists? false})
                                         :store! (fn [stored-path _remote-path]
                                                   (reset! stored {:path stored-path
                                                                   :content (slurp stored-path)
                                                                   :sha256 (drive/file-sha256! stored-path)})
                                                   {:verified true})})
                         local-path "2026/invoice.pdf"))]
             (match? {:stored-content "abc"
                      :fingerprints-match? true
                      :snapshot-removed? true}
                     {:stored-content (:content @stored)
                      :fingerprints-match? (= (:sha256 @stored) (:local-sha256 outcome))
                      :snapshot-removed? (not (.exists (java.io.File. ^String (:path @stored))))})))

(defflow failed-snapshot-copy-leaves-no-private-directory-flow
  (flow/flow "a source that cannot be copied leaves no snapshot directory behind"
             [snapshot-dirs (flow/return (fn [] (->> (.list (java.io.File. (System/getProperty "java.io.tmpdir")))
                                                     (filter #(.startsWith ^String % "proton-drive-snapshot"))
                                                     set)))
              before (flow/invoke snapshot-dirs)
              refusal (flow/invoke #(try (drive/upload-file! (drive/handler
                                                              {:root "Invoices" :override false}
                                                              {:remote-metadata! (constantly {:exists? false})
                                                               :store! (constantly {:verified true})})
                                                             "/nonexistent/invoice.pdf" "2026/invoice.pdf")
                                         (catch java.io.IOException e (class e))))
              after (flow/invoke snapshot-dirs)]
             (match? {:refusal java.nio.file.NoSuchFileException :leftovers #{}}
                     {:refusal refusal :leftovers (set/difference after before)})))

(defflow snapshot-lives-in-the-configured-staging-folder-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "proton-drive-store" (make-array FileAttribute 0)))
                 local-path (str workspace "/invoice.pdf")]
             (spit local-path "abc")
             {:workspace workspace :local-path local-path}))}
  (flow/flow "the upload snapshot is created under <runtime-dir>/staging, not system temp"
             [local-path (flow/get-state :local-path)
              workspace (flow/get-state :workspace)
              stored-path (flow/invoke #(atom nil))
              _ (flow/invoke #(drive/upload-file!
                               (drive/handler {:root "Invoices" :override false :runtime-dir (str workspace "/runtime")}
                                              {:remote-metadata! (constantly {:exists? false})
                                               :store! (fn [snapshot-path _remote-path]
                                                         (reset! stored-path snapshot-path)
                                                         {:verified true})})
                               local-path "2026/invoice.pdf"))]
             (match? {:under-staging? true :staging-empty? true}
                     {:under-staging? (.startsWith ^String @stored-path (str workspace "/runtime/staging/"))
                      :staging-empty? (empty? (.list (java.io.File. (str workspace "/runtime/staging"))))})))

(defflow only-a-browser-plan-names-the-original-local-file-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "proton-drive-plan" (make-array FileAttribute 0)))
                 local-path (str workspace "/invoice.pdf")]
             (spit local-path "abc")
             {:local-path local-path}))}
  (flow/flow "without a storage effect the plan points at the user's file, never at the private snapshot"
             [local-path (flow/get-state :local-path)
              upload! (flow/return (fn [effects]
                                     (drive/upload-file! (drive/handler {:root "Invoices"} effects)
                                                         local-path "2026/invoice.pdf")))
              planned (flow/invoke #(upload! {:remote-metadata! (constantly {:exists? false})}))
              stored (flow/invoke #(upload! {:remote-metadata! (constantly {:exists? false})
                                             :store! (constantly {:verified true})}))]
             (match? {:planned {:action :browser-required :local-path local-path}
                      :stored {:action :store}
                      :stored-names-a-local-path? false}
                     {:planned planned :stored stored
                      :stored-names-a-local-path? (contains? stored :local-path)})))

(defflow a-snapshot-folder-that-stays-behind-keeps-the-upload-outcome-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "proton-drive-leftover" (make-array FileAttribute 0)))
                 local-path (str workspace "/invoice.pdf")]
             (spit local-path "abc")
             {:workspace workspace :local-path local-path}))}
  (flow/flow "an upload that Drive verified is still reported when its empty snapshot folder can't be deleted"
             [local-path (flow/get-state :local-path)
              workspace (flow/get-state :workspace)
              snapshot-folder (flow/invoke #(atom nil))
              outcome (flow/invoke
                       #(let [delete-file io/delete-file]
                          (with-redefs [io/delete-file (fn [file & [silently]]
                                                         (if (= (io/file file) @snapshot-folder)
                                                           (or silently (throw (java.io.IOException. "synthetic")))
                                                           (delete-file file silently)))]
                            (drive/upload-file!
                             (drive/handler {:root "Invoices" :runtime-dir (str workspace "/runtime")}
                                            {:remote-metadata! (constantly {:exists? false})
                                             :store! (fn [snapshot-path _remote-path]
                                                       (reset! snapshot-folder (.getParentFile (io/file snapshot-path)))
                                                       {:verified true})})
                             local-path "2026/invoice.pdf"))))]
             (match? {:outcome {:action :store :stored {:verified true}} :left []}
                     {:outcome outcome :left (vec (.list ^java.io.File @snapshot-folder))})))
