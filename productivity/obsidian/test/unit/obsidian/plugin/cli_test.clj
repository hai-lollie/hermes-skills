(ns obsidian.plugin.cli-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [obsidian.plugin.cli :as cli]))

(deftest validate-config-reports-shape-without-personal-paths
  (let [answer (cli/run-command! {:vault "/synthetic/vault"
                                  :shared-memory-root "/synthetic/shared"
                                  :private-directories ["Private"]
                                  :maps {:home "Maps/Home.md"}
                                  :agent-access-note "System/Agent_Access.md"
                                  :private-entry-note "Private/START_HERE.md"}
                                 ["validate-config"])]
    (is (match? {:exit 0}
                answer))
    (is (= "{:valid true, :private-directories 1, :maps 1}"
           (:output answer)))))

(deftest resolve-command-uses-the-configured-vault
  (is (match? {:exit 0 :output "/synthetic/vault/Maps/Home.md"}
              (cli/run-command! {:vault "/synthetic/vault"}
                                ["resolve" "Maps/Home.md"]))))

(deftest pointer-command-formats-a-shared-memory-line
  (is (match? {:exit 0 :output "- Reading | 2026-12-21 | Maps/Reading.md"}
              (cli/run-command! {}
                                ["pointer" "Reading" "2026-12-21" "Maps/Reading.md"]))))

(deftest commands-reject-missing-arguments-and-unknown-verbs
  (doseq [arguments [["resolve"]
                     ["pointer" "Topic"]
                     ["validate-config" "unexpected"]
                     ["unknown"]]]
    (is (match? {:exit 2}
                (cli/run-command! {:vault "/synthetic/vault"} arguments))
        (pr-str arguments))))
