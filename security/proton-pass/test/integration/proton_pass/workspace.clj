(ns proton-pass.workspace
  (:import [java.nio.file Files FileVisitOption OpenOption Path]
           [java.nio.file.attribute FileAttribute PosixFilePermissions]))

(defn workspace!
  "Create a private throwaway directory for one flow."
  []
  (str (Files/createTempDirectory "proton-pass-flow" (make-array FileAttribute 0))))

(defn file!
  "Write text or bytes into a workspace file with the given permissions and return its path."
  [workspace file-name permissions content]
  (let [path (Path/of workspace (into-array String [file-name]))]
    (if (bytes? content)
      (Files/write path ^bytes content (make-array OpenOption 0))
      (Files/writeString path content (make-array OpenOption 0)))
    (Files/setPosixFilePermissions path (PosixFilePermissions/fromString permissions))
    (str path)))

(defn directory!
  "Create a workspace directory with the given permissions and return its path."
  [workspace directory-name permissions]
  (let [path (Path/of workspace (into-array String [directory-name]))]
    (Files/createDirectory path (make-array FileAttribute 0))
    (Files/setPosixFilePermissions path (PosixFilePermissions/fromString permissions))
    (str path)))

(defn delete-workspace!
  "Delete the flow's workspace tree without following links, for a defflow :cleanup."
  [{:keys [workspace]}]
  (with-open [entries (Files/walk (Path/of workspace (make-array String 0)) (make-array FileVisitOption 0))]
    (run! #(Files/delete %) (reverse (iterator-seq (.iterator entries))))))
