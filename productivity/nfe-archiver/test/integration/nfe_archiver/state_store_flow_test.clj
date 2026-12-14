(ns nfe-archiver.state-store-flow-test
  (:require [clojure.java.io :as io]
            [nfe-archiver.plugin.state-store :as store]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defflow atomic-state-and-content-fingerprints-flow
  {:init (fn [] {:workspace (str (Files/createTempDirectory "nfe-state" (make-array FileAttribute 0)))})}
  (flow/flow "state survives an atomic write and a fresh read"
             [workspace (flow/get-state :workspace)
              state-path (flow/return (str workspace "/archive.edn"))
              tempfile (flow/return (str workspace "/archive.edn.tmp"))
              document (flow/return {:fiscal-id "invoice-1" :remote-path "Proton/NFe/2026/shopping/invoice.pdf"})
              _ (flow/invoke #(store/save-state! state-path tempfile
                                                 {:pending {"invoice-1" document} :archived {}}))
              restored (flow/invoke #(store/read-state! state-path))]
             (match? {:pending {"invoice-1" document} :archived {}} restored))
  (flow/flow "the SHA-256 fingerprint identifies the exact file bytes"
             [workspace (flow/get-state :workspace)
              pdf-path (flow/return (str workspace "/document.pdf"))
              _ (flow/invoke #(spit pdf-path "abc"))
              fingerprint (flow/invoke #(store/file-sha256! pdf-path))]
             (match? "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad" fingerprint)
             (flow/invoke #(io/delete-file pdf-path))))

(defflow state-lock-serializes-critical-sections-flow
  {:init (fn [] {:workspace (str (Files/createTempDirectory "nfe-lock" (make-array FileAttribute 0)))})}
  (flow/flow "concurrent state transitions never overlap"
             [workspace (flow/get-state :workspace)
              state-path (flow/return (str workspace "/archive.edn"))
              active (flow/invoke #(atom 0))
              maximum-active (flow/invoke #(atom 0))
              worker (flow/return
                      (fn []
                        (store/with-state-lock!
                          state-path
                          (fn []
                            (swap! active inc)
                            (swap! maximum-active max @active)
                            (Thread/sleep 30)
                            (swap! active dec)))))
              futures (flow/invoke #(vec (map (fn [_] (future (worker))) (range 4))))
              _ (flow/invoke #(doseq [future-result futures] @future-result))]
             (match? 1 @maximum-active)))
