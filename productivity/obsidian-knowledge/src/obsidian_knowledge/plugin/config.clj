(ns obsidian-knowledge.plugin.config
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.walk :as walk])
  (:import [java.nio.file Files LinkOption]))

(defn- read-settings-file! [path]
  (when (Files/exists path (make-array LinkOption 0))
    (edn/read-string (slurp (.toFile path)))))

(defn expand-runtime-path [path environment]
  (let [home (get environment "HOME")
        hermes-home (or (get environment "HERMES_HOME")
                        (when home (str home "/.hermes")))]
    (when (and (string? path) (str/includes? path "${HERMES_HOME}") (nil? hermes-home))
      (throw (ex-info "HERMES_HOME or HOME is required by a configured runtime path" {:path path})))
    (if (and (string? path) hermes-home)
      (str/replace path "${HERMES_HOME}" hermes-home)
      path)))

(defn- merged [public-settings local-settings]
  (merge-with (fn [public-value local-value]
                (if (and (map? public-value) (map? local-value))
                  (merged public-value local-value)
                  local-value))
              public-settings local-settings))

(defn read-settings! [public-path local-path environment]
  (walk/postwalk #(expand-runtime-path % environment)
                 (merged (read-settings-file! public-path)
                         (read-settings-file! local-path))))

(defn load-settings! []
  (read-settings! (.toPath (io/file "config.edn"))
                  (.toPath (io/file "config.local.edn"))
                  {"HERMES_HOME" (System/getenv "HERMES_HOME")
                   "HOME" (System/getenv "HOME")}))
