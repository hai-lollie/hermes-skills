(ns obsidian.logic.pointers-test
  (:require [clojure.test :refer [deftest is]]
            [obsidian.logic.pointers :as pointers])
  (:import [clojure.lang ExceptionInfo]))

(deftest note-path-accepts-only-relative-markdown-notes
  (is (every? pointers/note-path?
              ["Maps/Home.md" "Permanent/202612210000_Memory.md" "Projects/ribon.dev.md"]))
  (is (not-any? pointers/note-path?
                [nil "" " " "/vault/Private.md" "../Private.md" "Maps/../Private.md"
                 "Maps//Home.md" "./Home.md" "Maps/Home.txt" "Maps\\Home.md"])))

(deftest private-note-recognizes-configured-subtrees
  (is (pointers/private-note? "Private/Health.md" ["Private"]))
  (is (pointers/private-note? "Private/Nested/Health.md" ["Private"]))
  (is (pointers/private-note? "Private/Health.md" ["Archive" "Private"]))
  (is (not (pointers/private-note? "Public/Health.md" ["Private"])))
  (is (not (pointers/private-note? "Private-notes/Health.md" ["Private"]))))

(deftest pointer-line-formats-topic-date-and-path
  (is (= "- Career notes | 2026-12-21 | Maps/Career.md"
         (pointers/pointer-line {:topic "Career notes"
                                 :date "2026-12-21"
                                 :path "Maps/Career.md"}))))

(deftest pointer-line-rejects-invalid-fields
  (is (thrown? ExceptionInfo
               (pointers/pointer-line {:topic " " :date "2026-12-21" :path "Maps/Home.md"})))
  (is (thrown? ExceptionInfo
               (pointers/pointer-line {:topic "Home" :date "2026-02-30" :path "Maps/Home.md"})))
  (is (thrown? ExceptionInfo
               (pointers/pointer-line {:topic "Home" :date "2026-12-21" :path "../Home.md"}))))

(deftest pointer-line-rejects-record-delimiters
  (doseq [pointer [{:topic "A | B" :date "2026-12-21" :path "Maps/Home.md"}
                   {:topic "A\nB" :date "2026-12-21" :path "Maps/Home.md"}
                   {:topic "Home" :date "2026-12-21" :path "Maps|Home.md"}
                   {:topic "Home" :date "2026-12-21" :path "Maps/Home\n.md"}]]
    (is (thrown? ExceptionInfo (pointers/pointer-line pointer))
        (pr-str pointer))))

(deftest resolve-note-path-joins-a-validated-note-to-its-vault
  (is (= "/tmp/synthetic-vault/Maps/Home.md"
         (pointers/resolve-note-path "/tmp/synthetic-vault" "Maps/Home.md")))
  (is (thrown? ExceptionInfo
               (pointers/resolve-note-path "/tmp/synthetic-vault" "../Home.md")))
  (is (thrown? ExceptionInfo
               (pointers/resolve-note-path "relative/vault" "Maps/Home.md"))))
