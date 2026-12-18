(ns obsidian-knowledge.plugin.index-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [obsidian-knowledge.plugin.index :as index])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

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
