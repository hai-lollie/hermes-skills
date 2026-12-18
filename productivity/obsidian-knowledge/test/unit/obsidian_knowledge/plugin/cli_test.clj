(ns obsidian-knowledge.plugin.cli-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [obsidian-knowledge.plugin.cli :as cli])
  (:import [java.nio.file Files Paths]
           [java.nio.file.attribute FileAttribute]))

(deftest search-command-reads-the-index-without-rebuilding
  (let [vault-path (Paths/get "/synthetic-vault" (make-array String 0))
        catalog {:vault "/synthetic-vault"
                 :generated-at "indexed-time"
                 :notes {"Permanent/Memory.md"
                         {:path "Permanent/Memory.md"
                          :title "Durable memory"
                          :type "permanent"
                          :tags ["agents"]
                          :body "Durable memory"}
                         "Permanent/Other.md"
                         {:path "Permanent/Other.md"
                          :title "Other memory"
                          :type "permanent"
                          :tags ["writing"]
                          :body "Memory"}
                         "Decisions/Third.md"
                         {:path "Decisions/Third.md"
                          :title "Third memory"
                          :type "decision"
                          :tags ["agents"]
                          :body "Memory"}}}
        boundaries {:canonical-path! (fn [path]
                                       (when-not (= "/synthetic-vault" (str path))
                                         (throw (ex-info "Wrong vault argument" {:path path})))
                                       vault-path)
                    :default-index-path (fn [& _] (throw (ex-info "Explicit index should win" {})))
                    :load-index! (fn [path]
                                   (when-not (= "/synthetic-index" (str path))
                                     (throw (ex-info "Wrong index argument" {:path (str path)})))
                                   catalog)
                    :refresh-index! (fn [& _] (throw (ex-info "Search must not rebuild" {})))}
        answer (cli/run-command! ["--vault" "/synthetic-vault" "--index" "/synthetic-index"
                                  "search" "memory" "--type" "permanent" "--tag" "agents" "--limit" "1"]
                                 boundaries)]
    (is (match? {:index-generated-at "indexed-time"
                 :total 1
                 :matches [{:path "Permanent/Memory.md"}]}
                answer))))

(deftest search-command-requires-values-for-value-options
  (let [vault-path (Paths/get "/synthetic-vault" (make-array String 0))
        catalog {:vault "/synthetic-vault"
                 :notes {"A.md" {:path "A.md" :title "Memory" :type "permanent"
                                 :tags ["agents"] :body "Memory"}}}
        boundaries {:environment-vault nil
                    :settings {:vault "/synthetic-vault" :index "/synthetic-index"}
                    :canonical-path! (constantly vault-path)
                    :load-index! (constantly catalog)}]
    (doseq [flag ["--type" "--tag" "--limit"]]
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Search option requires a value"
                            (cli/run-command! ["search" "memory" flag] boundaries))
          flag))
    (is (match? {:total 1 :matches [{:path "A.md"}]}
                (cli/run-command! ["search" "memory" "--type" "permanent"
                                   "--tag" "agents" "--limit" "1"]
                                  boundaries)))))

(deftest injected-environment-vault-selects-the-vault-without-config-vault-expansion
  (let [vault-path (Paths/get "/synthetic-vault" (make-array String 0))
        catalog {:vault "/synthetic-vault" :notes {}}
        boundaries {:environment-vault "/synthetic-vault"
                    :config! (fn [required-paths]
                               (is (= #{:index-path} required-paths))
                               {:index "/synthetic-index"})
                    :canonical-path! (fn [path]
                                       (is (= "/synthetic-vault" (str path)))
                                       vault-path)
                    :load-index! (constantly catalog)}
        answer (cli/run-command! ["search" "memory"] boundaries)]
    (is (match? {:query "memory" :total 0 :matches []} answer))))

(deftest local-settings-supply-vault-index-root-and-default-limit
  (let [vault-path (Paths/get "/synthetic-vault" (make-array String 0))
        index-path (Paths/get "/hermes-indexes/selected.edn" (make-array String 0))
        catalog {:vault "/synthetic-vault"
                 :notes {"A.md" {:path "A.md" :title "Memory A" :body "Memory"}
                         "B.md" {:path "B.md" :title "Memory B" :body "Memory"}}}
        boundaries {:settings {:vault "/synthetic-vault"
                               :index-root "/hermes-indexes"
                               :default-limit 1}
                    :canonical-path! (constantly vault-path)
                    :default-index-path (fn [vault index-root]
                                          (when-not (and (= vault-path vault) (= "/hermes-indexes" index-root))
                                            (throw (ex-info "Wrong configured index root" {})))
                                          index-path)
                    :load-index! (constantly catalog)}
        answer (cli/run-command! ["search" "memory"] boundaries)]
    (is (match? {:total 2 :matches [{:path "A.md"}]}
                answer))))

(deftest index-command-refreshes-the-selected-vault
  (let [vault-path (Paths/get "/synthetic-vault" (make-array String 0))
        index-path (Paths/get "/synthetic-index" (make-array String 0))
        boundaries {:canonical-path! (constantly vault-path)
                    :default-index-path (constantly index-path)
                    :refresh-index! (fn [vault index now!]
                                      {:vault (str vault)
                                       :index (str index)
                                       :generated-at (now!)
                                       :notes {"A.md" {} "B.md" {}}})
                    :now! (constantly "now")}
        answer (cli/run-command! ["--vault" "/synthetic-vault" "index"] boundaries)]
    (is (match? {:command :index
                 :vault "/synthetic-vault"
                 :index "/synthetic-index"
                 :generated-at "now"
                 :note-count 2}
                answer))))

(deftest show-command-reads-one-current-note
  (let [vault-path (Paths/get "/synthetic-vault" (make-array String 0))
        boundaries {:canonical-path! (constantly vault-path)
                    :read-note! (fn [vault relative-path]
                                  {:path relative-path
                                   :vault (str vault)
                                   :title "Current note"
                                   :body "Fresh Markdown"})}
        answer (cli/run-command! ["--vault" "/synthetic-vault" "show" "Permanent/A.md"] boundaries)]
    (is (match? {:path "Permanent/A.md"
                 :vault "/synthetic-vault"
                 :title "Current note"
                 :body "Fresh Markdown"}
                answer))))

(deftest show-loads-the-vault-without-requiring-an-index-path
  (let [vault-path (Paths/get "/synthetic-vault" (make-array String 0))
        boundaries {:environment-vault nil
                    :config! (fn [required-paths]
                               (is (= #{:vault} required-paths))
                               {:vault "/synthetic-vault"
                                :index-root "${HERMES_HOME}/unused"})
                    :canonical-path! (constantly vault-path)
                    :default-index-path (fn [& _] (throw (ex-info "Show must not select an index" {})))
                    :read-note! (fn [vault relative-path]
                                  {:path relative-path :vault (str vault) :body "Current"})}
        answer (cli/run-command! ["show" "A.md"] boundaries)]
    (is (match? {:path "A.md" :vault "/synthetic-vault" :body "Current"}
                answer))))

(deftest explicit-relative-paths-use-the-caller-directory-and-skip-config-expansion
  (let [vault-path (Paths/get "/caller/vault" (make-array String 0))
        index-path (Paths/get "/caller/state/index.edn" (make-array String 0))
        catalog {:vault "/caller/vault" :notes {}}
        boundaries {:caller-cwd "/caller"
                    :config! (fn [required-paths]
                               (is (= #{} required-paths))
                               {})
                    :canonical-path! (fn [path]
                                       (is (= vault-path path))
                                       vault-path)
                    :default-index-path (fn [& _] (throw (ex-info "Explicit index should win" {})))
                    :load-index! (fn [path]
                                   (is (= index-path path))
                                   catalog)}
        answer (cli/run-command! ["--vault" "vault" "--index" "state/index.edn"
                                  "search" "memory"]
                                 boundaries)]
    (is (match? {:query "memory" :total 0 :matches []} answer))))

(deftest stats-command-summarizes-the-existing-index
  (let [vault-path (Paths/get "/synthetic-vault" (make-array String 0))
        boundaries {:canonical-path! (constantly vault-path)
                    :default-index-path (constantly (Paths/get "/synthetic-index" (make-array String 0)))
                    :load-index! (constantly {:vault "/synthetic-vault"
                                              :generated-at "indexed-time"
                                              :notes {"A.md" {:type "permanent" :links ["B" "C"]}
                                                      "B.md" {:type "decision" :links []}
                                                      "C.md" {:type "permanent" :links ["A"]}}})}
        answer (cli/run-command! ["--vault" "/synthetic-vault" "stats"] boundaries)]
    (is (match? {:generated-at "indexed-time"
                 :note-count 3
                 :link-count 3
                 :types {"permanent" 2 "decision" 1}}
                answer))))

(deftest related-command-reads-links-from-the-index
  (let [vault-path (Paths/get "/synthetic-vault" (make-array String 0))
        boundaries {:canonical-path! (constantly vault-path)
                    :default-index-path (constantly (Paths/get "/synthetic-index" (make-array String 0)))
                    :load-index! (constantly {:vault "/synthetic-vault"
                                              :notes {"A.md" {:path "A.md" :title "A" :links ["B.md"]}
                                                      "B.md" {:path "B.md" :title "B" :links []}}})}
        answer (cli/run-command! ["--vault" "/synthetic-vault" "related" "A.md"] boundaries)]
    (is (match? {:path "A.md"
                 :outgoing [{:path "B.md"}]}
                answer))))

(deftest read-note-rejects-path-escapes-and-missing-files
  (let [root (Files/createTempDirectory "obsidian-knowledge-cli-test" (make-array FileAttribute 0))
        vault (.resolve root "vault")]
    (try
      (Files/createDirectories vault (make-array FileAttribute 0))
      (spit (.toFile (.resolve root "outside.md")) "Outside")
      (is (thrown? clojure.lang.ExceptionInfo (cli/read-note! vault "../outside.md")))
      (is (thrown? clojure.lang.ExceptionInfo (cli/read-note! vault "Missing.md")))
      (finally
        (Files/deleteIfExists (.resolve root "outside.md"))
        (Files/deleteIfExists vault)
        (Files/deleteIfExists root)))))

(deftest read-note-rejects-directory-symlink-escapes
  (let [root (Files/createTempDirectory "obsidian-knowledge-symlink-test" (make-array FileAttribute 0))
        vault (.resolve root "vault")
        outside (.resolve root "outside")]
    (try
      (Files/createDirectories vault (make-array FileAttribute 0))
      (Files/createDirectories outside (make-array FileAttribute 0))
      (spit (.toFile (.resolve vault "Inside.md")) "Inside")
      (spit (.toFile (.resolve outside "Secret.md")) "Synthetic secret")
      (Files/createSymbolicLink (.resolve vault "Linked") outside (make-array FileAttribute 0))
      (Files/createSymbolicLink (.resolve vault "Final.md") (.resolve outside "Secret.md")
                                (make-array FileAttribute 0))
      (is (thrown? clojure.lang.ExceptionInfo (cli/read-note! vault "Linked/Secret.md")))
      (is (thrown? clojure.lang.ExceptionInfo (cli/read-note! vault "Final.md")))
      (is (= "Inside" (:body (cli/read-note! vault "Inside.md"))))
      (finally
        (with-open [paths (Files/walk root (make-array java.nio.file.FileVisitOption 0))]
          (doseq [path (reverse (vec (.toArray paths)))]
            (Files/deleteIfExists path)))))))
