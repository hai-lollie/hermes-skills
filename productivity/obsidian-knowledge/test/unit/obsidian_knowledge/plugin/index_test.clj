(ns obsidian-knowledge.plugin.index-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [obsidian-knowledge.plugin.index :as index])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute FileTime PosixFilePermissions]))

(defn- delete-tree! [root]
  (when (Files/exists root (make-array java.nio.file.LinkOption 0))
    (with-open [paths (Files/walk root (make-array java.nio.file.FileVisitOption 0))]
      (doseq [path (reverse (vec (.toArray paths)))]
        (Files/deleteIfExists path)))))

(defn- markdown [title body]
  (str "---\nid: " title "\ntype: permanent\ntags: [test]\n---\n# " title "\n\n" body "\n"))

(deftest refresh-index-reuses-changes-removes-and-skips-hidden-notes
  (let [root (Files/createTempDirectory "obsidian-knowledge-test" (make-array FileAttribute 0))
        vault (.resolve root "vault")
        permanent (.resolve vault "Permanent")
        hidden (.resolve vault ".obsidian")
        index-path (.resolve root "state/index.edn")]
    (try
      (Files/createDirectories permanent (make-array FileAttribute 0))
      (Files/createDirectories hidden (make-array FileAttribute 0))
      (spit (.toFile (.resolve permanent "A.md")) (markdown "A" "Original"))
      (spit (.toFile (.resolve permanent "B.md")) (markdown "B" "Original"))
      (spit (.toFile (.resolve hidden "Hidden.md")) (markdown "Hidden" "Secret settings"))
      (spit (.toFile (.resolve permanent "Notes.txt")) "Not Markdown")
      (Files/createDirectories (.resolve permanent "Directory.md") (make-array FileAttribute 0))
      (let [first-index (index/refresh-index! vault index-path (constantly "first"))
            _ (spit (.toFile (.resolve permanent "B.md")) (markdown "B" "Changed and longer"))
            second-index (index/refresh-index! vault index-path (constantly "second"))
            _ (Files/delete (.resolve permanent "A.md"))
            third-index (index/refresh-index! vault index-path (constantly "third"))]
        (is (match? {:first-notes {"Permanent/A.md" {:indexed-at "first"}
                                   "Permanent/B.md" {:indexed-at "first"}}
                     :second-notes {"Permanent/A.md" {:indexed-at "first"}
                                    "Permanent/B.md" {:indexed-at "second"}}
                     :third-notes {"Permanent/B.md" {:indexed-at "second"}}
                     :hidden-absent true
                     :first-version 1
                     :non-notes-absent true
                     :persisted-count 1}
                    {:first-notes (:notes first-index)
                     :second-notes (:notes second-index)
                     :third-notes (:notes third-index)
                     :hidden-absent (not-any? #(str/includes? % "Hidden")
                                              (keys (:notes first-index)))
                     :first-version (:version first-index)
                     :non-notes-absent (not-any? #(or (str/includes? % "Directory")
                                                      (str/includes? % "Notes.txt"))
                                                 (keys (:notes first-index)))
                     :persisted-count (count (:notes (index/load-index! index-path)))})))
      (finally
        (delete-tree! root)))))

(deftest refresh-index-detects-same-size-content-with-a-preserved-timestamp
  (let [root (Files/createTempDirectory "obsidian-knowledge-refresh-test" (make-array FileAttribute 0))
        vault (.resolve root "vault")
        note (.resolve vault "A.md")
        index-path (.resolve root "index.edn")
        modified-time (FileTime/fromMillis 1700000000000)]
    (try
      (Files/createDirectories vault (make-array FileAttribute 0))
      (spit (.toFile note) (markdown "A" "Before"))
      (Files/setLastModifiedTime note modified-time)
      (let [first-index (index/refresh-index! vault index-path (constantly "first"))
            first-note (get-in first-index [:notes "A.md"])]
        (spit (.toFile note) (markdown "A" "After!"))
        (Files/setLastModifiedTime note modified-time)
        (let [second-index (index/refresh-index! vault index-path (constantly "second"))
              second-note (get-in second-index [:notes "A.md"])]
          (is (match? {:same-signature true
                       :hash-changed true
                       :summary "After!"
                       :indexed-at "second"}
                      {:same-signature (= (:signature first-note) (:signature second-note))
                       :hash-changed (not= (:sha256 first-note) (:sha256 second-note))
                       :summary (:summary second-note)
                       :indexed-at (:indexed-at second-note)}))))
      (finally
        (delete-tree! root)))))

(deftest refresh-index-reparses-notes-without-the-current-parser-version
  (let [root (Files/createTempDirectory "obsidian-knowledge-parser-version-test" (make-array FileAttribute 0))
        vault (.resolve root "vault")
        note (.resolve vault "A.md")
        index-path (.resolve root "index.edn")]
    (try
      (Files/createDirectories vault (make-array FileAttribute 0))
      (spit (.toFile note)
            "---\r\ntags: [\"agents\", \"memory\"]\r\n---\r\n# Parser fixture\r\n\r\nBody.\r\n")
      (let [first-index (index/refresh-index! vault index-path (constantly "first"))
            stale-note (-> (get-in first-index [:notes "A.md"])
                           (assoc :title "Stale title" :tags ["stale"] :indexed-at "stale")
                           (dissoc :parser-version))
            stale-index (assoc-in first-index [:notes "A.md"] stale-note)]
        (spit (.toFile index-path) (pr-str stale-index))
        (let [refreshed-note (get-in (index/refresh-index! vault index-path (constantly "fresh"))
                                     [:notes "A.md"])]
          (is (match? {:title "Parser fixture"
                       :tags ["agents" "memory"]
                       :parser-version 1
                       :indexed-at "fresh"}
                      refreshed-note))))
      (finally
        (delete-tree! root)))))

(deftest load-index-never-evaluates-edn-forms
  (let [root (Files/createTempDirectory "obsidian-knowledge-reader-test" (make-array FileAttribute 0))
        index-path (.resolve root "index.edn")
        marker (.resolve root "reader-evaluated")]
    (try
      (spit (.toFile index-path)
            (str "{:version #=(do (spit " (pr-str (str marker)) " \"executed\") 1)}"))
      (is (thrown? Exception (index/load-index! index-path)))
      (is (not (Files/exists marker (make-array java.nio.file.LinkOption 0))))
      (finally
        (delete-tree! root)))))

(deftest default-index-path-distinguishes-canonical-vaults
  (let [root (Files/createTempDirectory "obsidian-knowledge-path-test" (make-array FileAttribute 0))
        first-vault (.resolve root "one")
        second-vault (.resolve root "two")]
    (try
      (Files/createDirectories first-vault (make-array FileAttribute 0))
      (Files/createDirectories second-vault (make-array FileAttribute 0))
      (is (not= (index/default-index-path first-vault)
                (index/default-index-path second-vault)))
      (finally
        (delete-tree! root)))))

(deftest ignore-markers-exclude-private-directories
  (let [root (Files/createTempDirectory "obsidian-knowledge-privacy-test" (make-array FileAttribute 0))
        vault (.resolve root "vault")
        private (.resolve vault "Private")
        index-path (.resolve root "index.edn")]
    (try
      (Files/createDirectories private (make-array FileAttribute 0))
      (spit (.toFile (.resolve vault "Public.md")) "# Public fixture\n")
      (spit (.toFile (.resolve private ".obsidian-knowledge-ignore")) "")
      (spit (.toFile (.resolve private "Health.md")) "# Synthetic private fixture\n")
      (let [catalog (index/refresh-index! vault index-path (constantly "now"))]
        (is (= #{"Public.md"} (set (keys (:notes catalog))))))
      (finally
        (delete-tree! root)))))

(deftest ignore-marker-on-the-vault-root-excludes-every-note
  (let [root (Files/createTempDirectory "obsidian-knowledge-root-privacy-test" (make-array FileAttribute 0))
        vault (.resolve root "vault")
        index-path (.resolve root "index.edn")]
    (try
      (Files/createDirectories (.resolve vault "Permanent") (make-array FileAttribute 0))
      (spit (.toFile (.resolve vault "Public.md")) "# Root fixture\n")
      (spit (.toFile (.resolve vault "Permanent/A.md")) "# Nested fixture\n")
      (spit (.toFile (.resolve vault ".obsidian-knowledge-ignore")) "")
      (let [catalog (index/refresh-index! vault index-path (constantly "now"))]
        (is (= {} (:notes catalog))))
      (finally
        (delete-tree! root)))))

(deftest invalid-vault-listing-preserves-the-existing-index
  (let [root (Files/createTempDirectory "obsidian-knowledge-listing-test" (make-array FileAttribute 0))
        vault (.resolve root "vault")
        note (.resolve vault "A.md")
        index-path (.resolve root "index.edn")]
    (try
      (Files/createDirectories vault (make-array FileAttribute 0))
      (spit (.toFile note) "# Original fixture\n")
      (let [original (index/refresh-index! vault index-path (constantly "original"))]
        (Files/delete note)
        (Files/delete vault)
        (spit (.toFile vault) "A regular file is not a vault")
        (is (thrown? clojure.lang.ExceptionInfo
                     (index/refresh-index! vault index-path (constantly "replacement"))))
        (is (= original (index/load-index! index-path))))
      (finally
        (delete-tree! root)))))

(deftest save-index-protects-new-parents-without-chmodding-shared-ones
  (let [root (Files/createTempDirectory "obsidian-knowledge-permissions-test" (make-array FileAttribute 0))
        vault (.resolve root "vault")
        shared-parent (.resolve root "shared")
        dedicated-parent (.resolve root "private/indexes")
        shared-index (.resolve shared-parent "index.edn")
        dedicated-index (.resolve dedicated-parent "index.edn")]
    (try
      (Files/createDirectories vault (make-array FileAttribute 0))
      (Files/createDirectories shared-parent (make-array FileAttribute 0))
      (Files/setPosixFilePermissions shared-parent (PosixFilePermissions/fromString "rwxrwxrwx"))
      (spit (.toFile (.resolve vault "A.md")) "# Permission fixture\n")
      (index/refresh-index! vault dedicated-index (constantly "dedicated"))
      (index/refresh-index! vault shared-index (constantly "shared"))
      (is (match? {:dedicated-parent "rwx------"
                   :shared-parent "rwxrwxrwx"
                   :index-file "rw-------"}
                  {:dedicated-parent (PosixFilePermissions/toString
                                      (Files/getPosixFilePermissions dedicated-parent
                                                                     (make-array java.nio.file.LinkOption 0)))
                   :shared-parent (PosixFilePermissions/toString
                                   (Files/getPosixFilePermissions shared-parent
                                                                  (make-array java.nio.file.LinkOption 0)))
                   :index-file (PosixFilePermissions/toString
                                (Files/getPosixFilePermissions shared-index
                                                               (make-array java.nio.file.LinkOption 0)))}))
      (finally
        (delete-tree! root)))))
