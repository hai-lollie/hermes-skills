(ns obsidian-knowledge.plugin.config-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [obsidian-knowledge.plugin.config :as config])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(deftest local-settings-override-defaults-and-expand-hermes-home
  (let [root (Files/createTempDirectory "obsidian-knowledge-config-test" (make-array FileAttribute 0))
        public-path (.resolve root "config.edn")
        local-path (.resolve root "config.local.edn")]
    (try
      (spit (.toFile public-path)
            "{:index-root \"${HERMES_HOME}/obsidian-knowledge/indexes\" :default-limit 10 :ui {:enabled true}}")
      (spit (.toFile local-path)
            (pr-str {:vault "/home/test/Vault"
                     :index-root "${HERMES_HOME}/custom-index"
                     :default-limit 25
                     :ui {:theme "light"}}))
      (is (match? {:vault "/home/test/Vault"
                   :index-root "/home/test/.hermes/custom-index"
                   :default-limit 25
                   :ui {:enabled true :theme "light"}}
                  (config/read-settings! public-path local-path {"HOME" "/home/test"})))
      (finally
        (Files/deleteIfExists public-path)
        (Files/deleteIfExists local-path)
        (Files/deleteIfExists root)))))

(deftest local-scalar-can-replace-a-public-map
  (let [root (Files/createTempDirectory "obsidian-knowledge-config-shape-test" (make-array FileAttribute 0))
        public-path (.resolve root "config.edn")
        local-path (.resolve root "config.local.edn")]
    (try
      (spit (.toFile public-path) "{:ui {:enabled true}}")
      (spit (.toFile local-path) "{:ui \"light\"}")
      (is (= {:ui "light"} (config/read-settings! public-path local-path {})))
      (finally
        (Files/deleteIfExists public-path)
        (Files/deleteIfExists local-path)
        (Files/deleteIfExists root)))))
