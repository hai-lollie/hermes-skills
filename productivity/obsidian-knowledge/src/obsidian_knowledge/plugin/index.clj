(ns obsidian-knowledge.plugin.index
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [obsidian-knowledge.logic.notes :as notes])
  (:import [java.math BigInteger]
           [java.nio.file CopyOption Files LinkOption Paths StandardCopyOption]
           [java.nio.file.attribute FileAttribute PosixFilePermissions]
           [java.security MessageDigest]))

(def ^:private parser-version 1)

(defn canonical-path! [path]
  (let [path-object (if (instance? java.nio.file.Path path) path (.toPath (io/file path)))]
    (.toRealPath path-object (make-array LinkOption 0))))

(defn- hidden-file? [file]
  (str/starts-with? (.getName file) "."))

(defn- excluded-directory?! [file]
  (let [marker (.resolve (.toPath file) ".obsidian-knowledge-ignore")]
    (Files/exists marker (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))))

(defn- directory-listing! [directory]
  (let [files (.listFiles directory)]
    (when (nil? files)
      (throw (ex-info "Cannot list vault directory" {:directory (str directory)})))
    (sort-by #(.getName %) files)))

(defn- note-files! [directory]
  (if (excluded-directory?! directory)
    []
    (mapcat (fn [file]
              (let [path (.toPath file)]
                (cond
                  (or (hidden-file? file) (excluded-directory?! file)) []
                  (Files/isDirectory path (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])) (note-files! file)
                  (and (Files/isRegularFile path (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))
                       (str/ends-with? (str/lower-case (.getName file)) ".md")) [file]
                  :else [])))
            (directory-listing! directory))))

(defn- relative-note-path [vault-path file]
  (str/replace (str (.relativize vault-path (.toPath file))) "\\" "/"))

(defn- file-signature! [file]
  (let [path (.toPath file)]
    {:size (Files/size path)
     :modified-ms (.toMillis (Files/getLastModifiedTime path (make-array LinkOption 0)))}))

(defn- content-sha256! [file]
  (let [digest (.digest (MessageDigest/getInstance "SHA-256") (Files/readAllBytes (.toPath file)))]
    (format "%064x" (BigInteger. 1 digest))))

(defn load-index! [index-path]
  (when (Files/exists index-path (make-array LinkOption 0))
    (edn/read-string (slurp (.toFile index-path)))))

(defn- save-index! [index-path catalog]
  (Files/createDirectories (.getParent index-path)
                           (into-array FileAttribute
                                       [(PosixFilePermissions/asFileAttribute
                                         (PosixFilePermissions/fromString "rwx------"))]))
  (let [temporary-path (.resolveSibling index-path (str ".index-" (random-uuid) ".edn"))]
    (Files/createFile temporary-path
                      (into-array FileAttribute
                                  [(PosixFilePermissions/asFileAttribute
                                    (PosixFilePermissions/fromString "rw-------"))]))
    (spit (.toFile temporary-path) (pr-str catalog))
    (try
      (Files/move temporary-path index-path
                  (into-array CopyOption [StandardCopyOption/ATOMIC_MOVE StandardCopyOption/REPLACE_EXISTING]))
      (catch java.nio.file.AtomicMoveNotSupportedException _
        (Files/move temporary-path index-path
                    (into-array CopyOption [StandardCopyOption/REPLACE_EXISTING]))))))

(defn- indexed-note! [vault-path file previous-note indexed-at]
  (let [relative-path (relative-note-path vault-path file)
        signature (file-signature! file)
        sha256 (content-sha256! file)]
    (if (and (= parser-version (:parser-version previous-note))
             (= signature (:signature previous-note))
             (= sha256 (:sha256 previous-note)))
      previous-note
      (merge (notes/note-from-markdown relative-path (slurp file))
             {:parser-version parser-version
              :signature signature
              :sha256 sha256
              :indexed-at indexed-at}))))

(defn refresh-index! [vault-root index-path now!]
  (let [vault-path (canonical-path! vault-root)
        canonical-vault (str vault-path)
        previous-index (load-index! index-path)
        previous-notes (when (= canonical-vault (:vault previous-index)) (:notes previous-index))
        indexed-at (now!)
        catalog (reduce (fn [acc file]
                          (let [relative-path (relative-note-path vault-path file)
                                previous-note (get previous-notes relative-path)]
                            (assoc acc relative-path
                                   (indexed-note! vault-path file previous-note indexed-at))))
                        {}
                        (note-files! (.toFile vault-path)))
        next-index {:version 1
                    :vault canonical-vault
                    :generated-at indexed-at
                    :notes catalog}]
    (save-index! index-path next-index)
    next-index))

(defn default-index-path
  ([vault-root]
   (default-index-path vault-root nil))
  ([vault-root index-root]
   (let [canonical-vault (str (canonical-path! vault-root))
         digest (.digest (MessageDigest/getInstance "SHA-256")
                         (.getBytes canonical-vault java.nio.charset.StandardCharsets/UTF_8))
         vault-key (format "%064x" (BigInteger. 1 digest))]
     (if index-root
       (Paths/get index-root (into-array String [(str vault-key ".edn")]))
       (Paths/get (System/getProperty "user.home")
                  (into-array String [".local" "state" "obsidian-knowledge" (str vault-key ".edn")]))))))
