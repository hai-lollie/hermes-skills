(ns package-tracker.config-test
  (:require [babashka.process :as process]
            [clojure.edn :as edn]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [matcher-combinators.test :refer [match?]]
            [package-tracker.plugin.config :as config]
            [package-tracker.workspace :as workspace]))

(use-fixtures :once workspace/delete-workspaces-fixture)

(defn- config-directory!
  "A workspace holding a public config.edn and, when given, a config.local.edn."
  [public-settings local-settings]
  (let [directory (workspace/workspace! "package-tracker-config")]
    (spit (str directory "/config.edn") (pr-str public-settings))
    (when local-settings
      (spit (str directory "/config.local.edn") (pr-str local-settings)))
    directory))

(defn- runtime-paths
  "Runtime paths under one placeholder, as a public config.edn ships them."
  [root]
  {:messages-dir (str root "/package-tracker/messages")
   :state-file (str root "/package-tracker/tracking.edn")
   :tempfile (str root "/package-tracker/tracking.edn.tmp")})

(def ^:private public-alerts
  {:alerts {:lead-minutes 2 :quiet-hours {:from "22:00" :to "07:30"}}})

(deftest local-settings-override-public-values-and-keep-nested-siblings-test
  (let [directory (config-directory! (merge public-alerts (runtime-paths "/srv/tracker"))
                                     {:alerts {:lead-minutes 5}})]
    (is (match? {:alerts {:lead-minutes 5 :quiet-hours {:from "22:00" :to "07:30"}}}
                (config/load-config! (str directory "/config.edn"))))))

(deftest a-local-nil-switches-off-a-public-setting-test
  (let [directory (config-directory! (merge public-alerts (runtime-paths "/srv/tracker"))
                                     {:alerts {:quiet-hours nil}})]
    (is (= {:lead-minutes 2 :quiet-hours nil}
           (:alerts (config/load-config! (str directory "/config.edn")))))))

(deftest the-lookup-log-follows-its-setting-or-stays-where-it-was-documented-test
  (let [home (or (System/getenv "HERMES_HOME") (str (System/getenv "HOME") "/.hermes"))
        lookup-log (fn [settings]
                     (let [directory (config-directory! (merge (runtime-paths "/srv/tracker") settings) nil)]
                       (:lookup-log (config/load-config! (str directory "/config.edn")))))]
    (is (= (str home "/package-tracker/lookups.json") (lookup-log {})))
    (is (= (str (System/getenv "HOME") "/logs/pages.json") (lookup-log {:lookup-log "${HOME}/logs/pages.json"})))))

(defn- messages-dir-in-environment
  "The :messages-dir that load-config! resolves in a separate bb process with this environment."
  [config-file environment]
  (let [program (pr-str `(do (require 'package-tracker.plugin.config)
                             (prn (:messages-dir (package-tracker.plugin.config/load-config! ~config-file)))))
        result (process/shell {:out :string :err :string :continue true
                               :env (merge {"PATH" (System/getenv "PATH")} environment)}
                              "bb" "-cp" (str (System/getProperty "user.dir") "/src") "-e" program)]
    (when (zero? (:exit result))
      (edn/read-string (:out result)))))

(deftest hermes-home-placeholder-follows-the-environment-test
  (let [directory (config-directory! (runtime-paths "${HERMES_HOME}") nil)
        config-file (str directory "/config.edn")]
    (testing "HERMES_HOME wins when it is set"
      (is (= "/srv/hermes/package-tracker/messages"
             (messages-dir-in-environment config-file {"HERMES_HOME" "/srv/hermes" "HOME" "/home/user"}))))
    (testing "without HERMES_HOME the placeholder falls back to .hermes under HOME"
      (is (= "/home/user/.hermes/package-tracker/messages"
             (messages-dir-in-environment config-file {"HOME" "/home/user"}))))))
