(ns obsidian.plugin.config-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [obsidian.plugin.config :as config])
  (:import [clojure.lang ExceptionInfo]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(deftest read-settings-merges-overrides-and-expands-runtime-roots
  (let [root (Files/createTempDirectory "obsidian-config-test" (make-array FileAttribute 0))
        public-path (.resolve root "config.edn")
        local-path (.resolve root "config.local.edn")]
    (try
      (spit (.toFile public-path)
            (pr-str {:vault "/default/vault"
                     :shared-memory-root "/default/shared"
                     :private-directories ["Private"]
                     :maps {:home "Maps/Home.md"}
                     :agent-access-note "System/Agent_Access.md"
                     :private-entry-note "Private/START_HERE.md"}))
      (spit (.toFile local-path)
            (pr-str {:vault "${HERMES_HOME}/Synthetic Vault"
                     :shared-memory-root "${HERMES_HOME}/shared"
                     :maps {:projects "Maps/Projects.md"}}))
      (is (match? {:vault "/synthetic-hermes/Synthetic Vault"
                   :shared-memory-root "/synthetic-hermes/shared"
                   :private-directories ["Private"]
                   :maps {:home "Maps/Home.md"
                          :projects "Maps/Projects.md"}
                   :agent-access-note "System/Agent_Access.md"
                   :private-entry-note "Private/START_HERE.md"}
                  (config/read-settings! public-path local-path
                                         {"HERMES_HOME" "/synthetic-hermes"})))
      (finally
        (Files/deleteIfExists public-path)
        (Files/deleteIfExists local-path)
        (Files/deleteIfExists root)))))

(deftest local-scalar-replaces-a-public-map
  (let [root (Files/createTempDirectory "obsidian-config-shape-test" (make-array FileAttribute 0))
        public-path (.resolve root "config.edn")
        local-path (.resolve root "config.local.edn")]
    (try
      (spit (.toFile public-path)
            (pr-str {:vault "/default/vault"
                     :shared-memory-root "/default/shared"
                     :private-directories ["Private"]
                     :maps {:home "Maps/Home.md"}
                     :agent-access-note "System/Agent_Access.md"
                     :private-entry-note "Private/START_HERE.md"
                     :ui {:enabled true}}))
      (spit (.toFile local-path) "{:ui \"light\"}")
      (is (= "light"
             (:ui (config/read-settings! public-path local-path {}))))
      (finally
        (Files/deleteIfExists public-path)
        (Files/deleteIfExists local-path)
        (Files/deleteIfExists root)))))

(deftest runtime-path-expansion-derives-hermes-home-and-preserves-nil
  (is (= "/home/synthetic/.hermes/vault"
         (config/expand-runtime-path "${HERMES_HOME}/vault"
                                     {"HOME" "/home/synthetic"})))
  (is (= "/home/synthetic/.hermes/vault"
         (config/expand-runtime-path "${HERMES_HOME}/vault"
                                     {"HERMES_HOME" ""
                                      "HOME" "/home/synthetic"})))
  (is (nil? (config/expand-runtime-path nil {"HERMES_HOME" "/hermes"}))))

(deftest validate-settings-checks-roots-collections-and-note-paths
  (let [valid {:vault "/synthetic/vault"
               :shared-memory-root "/synthetic/shared"
               :private-directories ["Private"]
               :maps {:home "Maps/Home.md"}
               :agent-access-note "System/Agent_Access.md"
               :private-entry-note "Private/START_HERE.md"}]
    (is (= valid (config/validate-settings valid)))
    (doseq [settings [nil
                      {}
                      (assoc valid :vault "relative/vault")
                      (assoc valid :shared-memory-root "relative/shared")
                      (assoc valid :private-directories "Private")
                      (assoc valid :private-directories ["/Private"])
                      (assoc valid :private-directories ["Private" "../Private"])
                      (assoc valid :maps ["Maps/Home.md"])
                      (assoc valid :maps {:home "../Home.md"})
                      (assoc valid :maps {:home "Maps/Home.md" :bad "../Home.md"})
                      (assoc valid :agent-access-note "System")
                      (assoc valid :private-entry-note "../Private.md")]]
      (is (thrown? ExceptionInfo (config/validate-settings settings))
          (pr-str settings)))))
