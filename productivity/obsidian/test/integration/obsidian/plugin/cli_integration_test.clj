(ns obsidian.plugin.cli-integration-test
  (:require [clojure.test :refer [deftest is]]
            [clojure.string :as str]
            [obsidian.plugin.cli :as cli])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(deftest configured-cli-validates-synthetic-settings
  (let [root (Files/createTempDirectory "obsidian-cli-integration" (make-array FileAttribute 0))
        public-path (.resolve root "config.edn")
        local-path (.resolve root "missing-local.edn")]
    (try
      (spit (.toFile public-path)
            (pr-str {:vault (str root "/vault")
                     :shared-memory-root (str root "/shared")
                     :private-directories ["Private"]
                     :maps {:home "Maps/Home.md"}
                     :agent-access-note "System/Agent_Access.md"
                     :private-entry-note "Private/START_HERE.md"}))
      (let [output (with-out-str
                     (is (= 0 (cli/main! ["validate-config"]
                                         {"OBSIDIAN_CONFIG" (str public-path)
                                          "OBSIDIAN_CONFIG_LOCAL" (str local-path)}))))]
        (is (str/includes? output "{:valid true, :private-directories 1, :maps 1}"))
        (is (not (str/includes? output (str root)))))
      (finally
        (Files/deleteIfExists public-path)
        (Files/deleteIfExists root)))))
