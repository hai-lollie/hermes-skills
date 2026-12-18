(ns obsidian-knowledge.logic.notes-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [obsidian-knowledge.logic.notes :as notes]))

(deftest note-from-markdown-reads-identity-properties-and-links
  (let [note (notes/note-from-markdown
              "Permanent/Layered memory.md"
              (str "---\n"
                   "id: 20261217231401\n"
                   "type: permanent\n"
                   "tags: [agents, memory]\n"
                   "---\n"
                   "# Layered memory\n\n"
                   "Markdown is canonical.\n\n"
                   "- [[Derived indexes|Indexes]]\n"
                   "- [[Maps/Home#Knowledge|Home]]\n"))]
    (is (match? {:id "20261217231401"
                 :title "Layered memory"
                 :type "permanent"
                 :tags ["agents" "memory"]
                 :links ["Derived indexes" "Maps/Home"]
                 :summary "Markdown is canonical."}
                note))))

(deftest note-from-markdown-accepts-crlf-frontmatter
  (let [note (notes/note-from-markdown
              "Permanent/Windows.md"
              "---\r\nid: windows-note\r\ntype: permanent\r\n---\r\n# Windows note\r\n\r\nBody.\r\n")]
    (is (match? {:id "windows-note"
                 :type "permanent"
                 :title "Windows note"
                 :body "# Windows note\n\nBody."}
                note))))

(deftest note-from-markdown-normalizes-each-inline-tag
  (let [note (notes/note-from-markdown
              "Permanent/Tags.md"
              "---\nid: \"\"\ntags: [\"agents\", \"memory\", writing, \" spaced \", \"\"]\n---\n# Tags\n")]
    (is (= ["agents" "memory" "writing" " spaced " ""] (:tags note)))
    (is (= "" (:id note)))))

(deftest search-notes-ranks-exact-titles-before-body-mentions
  (let [catalog [{:path "Permanent/Durable memory.md"
                  :id "note-1"
                  :title "Durable memory"
                  :type "permanent"
                  :tags ["agents"]
                  :summary "Knowledge with a stable home."
                  :body "Knowledge with a stable home."}
                 {:path "Permanent/Agent context.md"
                  :id "note-2"
                  :title "Agent context"
                  :type "permanent"
                  :tags ["agents"]
                  :summary "A body mention."
                  :body "Durable memory should not fill every prompt."}]
        matches (notes/search-notes catalog {:query "Durable memory" :limit 5})]
    (is (= ["Permanent/Durable memory.md" "Permanent/Agent context.md"]
           (mapv :path (:matches matches))))))

(deftest search-notes-filters-before-limiting
  (let [catalog [{:path "Permanent/A.md" :title "Memory A" :type "permanent" :tags ["agents" "memory"] :body "Memory"}
                 {:path "Permanent/B.md" :title "Memory B" :type "permanent" :tags ["agents"] :body "Memory"}
                 {:path "Decisions/C.md" :title "Memory C" :type "decision" :tags ["agents"] :body "Memory"}
                 {:path "Permanent/D.md" :title "Memory D" :type "permanent" :tags ["writing"] :body "Memory"}]
        matches (notes/search-notes catalog {:query "memory" :type "permanent" :tag "agents" :limit 1})]
    (is (match? {:total 2
                 :matches [{:path "Permanent/A.md" :snippet "Memory"}]}
                matches))))

(deftest blank-search-matches-nothing
  (let [answer (notes/search-notes [{:path "Permanent/A.md" :title "Memory" :body "Memory"}] {:query ""})]
    (is (= {:total 0 :matches []} (select-keys answer [:total :matches])))))

(deftest related-notes-follows-outgoing-and-incoming-links
  (let [catalog [{:path "Permanent/A.md" :id "a" :title "Layered memory" :type "permanent" :links ["Permanent/B.md"]}
                 {:path "Permanent/B.md" :id "b" :title "Derived indexes" :type "permanent" :links []}
                 {:path "Permanent/C.md" :id "c" :title "Context budgets" :type "permanent" :links ["Layered memory"]}
                 {:path "Permanent/D.md" :id "d" :title "Other" :type "permanent" :links ["Missing"]}]
        neighbors (notes/related-notes catalog "Permanent/A.md")]
    (is (match? {:outgoing [{:path "Permanent/B.md"}]
                 :incoming [{:path "Permanent/C.md"}]}
                neighbors))))

(deftest related-notes-resolves-filenames-and-returns-all-duplicates
  (let [catalog [{:path "Permanent/A.md" :id "a" :title "Anchor" :type "permanent" :links ["B"]}
                 {:path "Permanent/B.md" :id "b1" :title "First B" :type "permanent" :links []}
                 {:path "Archive/B.md" :id "b2" :title "Second B" :type "permanent" :links []}
                 {:path "Permanent/C.md" :id "c" :title "Incoming" :type "permanent" :links ["A"]}]
        neighbors (notes/related-notes catalog "Permanent/A.md")]
    (is (match? {:outgoing [{:path "Archive/B.md"}
                            {:path "Permanent/B.md"}]
                 :incoming [{:path "Permanent/C.md"}]}
                neighbors))))

(deftest note-from-markdown-removes-both-quote-delimiters
  (let [note (notes/note-from-markdown "Permanent/Quoted.md" "---\nid: \"quoted-id\"\n---\n# Quoted\n")]
    (is (= "quoted-id" (:id note)))))

(deftest note-from-markdown-keeps-malformed-inline-values-unmodified
  (let [note (notes/note-from-markdown
              "Permanent/Malformed.md"
              "---\nid: \"unterminated\ntags: [agents\n---\n# Malformed\n")]
    (is (match? {:id "\"unterminated"
                 :tags "[agents"}
                note))))

(deftest note-from-markdown-keeps-lone-quote-values-unmodified
  (let [note (notes/note-from-markdown
              "Permanent/Lone quote.md"
              (str "---\n"
                   "id: \"\n"
                   "tags: [\"]\n"
                   "---\n# Lone quote\n"))]
    (is (match? {:id "\"" :tags ["\""]} note))))

(deftest note-from-markdown-falls-back-to-the-filename
  (let [note (notes/note-from-markdown "Permanent/Fallback title.md" "A note without a heading.")]
    (is (= "Fallback title" (:title note)))))

(deftest search-notes-combines-phrase-and-term-evidence
  (let [answer (notes/search-notes [{:path "Permanent/Memory.md"
                                     :title "Memory"
                                     :tags ["memory"]
                                     :body "Memory"}]
                                   {:query "memory"})]
    (is (= 745 (get-in answer [:matches 0 :score])))))
