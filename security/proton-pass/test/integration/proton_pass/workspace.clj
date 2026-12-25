(ns proton-pass.workspace
  (:import [java.nio.file Files FileVisitOption Path]
           [java.nio.file.attribute FileAttribute]))

(defn workspace!
  "Create a private throwaway directory for one flow."
  []
  (str (Files/createTempDirectory "proton-pass-flow" (make-array FileAttribute 0))))

(defn delete-workspace!
  "Delete the flow's workspace tree without following links, for a defflow :cleanup."
  [{:keys [workspace]}]
  (with-open [entries (Files/walk (Path/of workspace (make-array String 0)) (make-array FileVisitOption 0))]
    (run! #(Files/delete %) (reverse (iterator-seq (.iterator entries))))))
