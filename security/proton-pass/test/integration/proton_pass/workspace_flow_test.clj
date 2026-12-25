(ns proton-pass.workspace-flow-test
  (:require [clojure.java.io :as io]
            [proton-pass.workspace :as workspace]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- linked-workspaces!
  "Create two workspaces, the first holding a link to the second."
  []
  (let [workspace (workspace/workspace!)
        linked (workspace/workspace!)]
    (spit (io/file linked "keep.txt") "synthetic")
    (Files/createSymbolicLink (.toPath (io/file workspace "link")) (.toPath (io/file linked))
                              (make-array FileAttribute 0))
    {:workspace workspace :linked linked}))

(defflow deleting-a-workspace-keeps-what-its-links-point-at-flow
  {:init linked-workspaces!
   :cleanup #(workspace/delete-workspace! {:workspace (:linked %)})}
  (flow/flow "cleanup removes the link, never the files behind it"
             [workspace (flow/get-state :workspace)
              linked (flow/get-state :linked)
              _ (flow/invoke #(workspace/delete-workspace! {:workspace workspace}))
              remaining (flow/invoke #(hash-map :workspace? (.exists (io/file workspace))
                                                :linked-file? (.exists (io/file linked "keep.txt"))))]
             (match? {:workspace? false :linked-file? true} remaining)))
