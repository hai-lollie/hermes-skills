(ns obsidian-knowledge.plugin.config
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str])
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

(defn- expand-selected-index-path [settings environment]
  (cond
    (contains? settings :index) (update settings :index expand-runtime-path environment)
    (contains? settings :index-root) (update settings :index-root expand-runtime-path environment)
    :else settings))

(defn- expand-required-paths [settings environment required-paths]
  (cond-> settings
    (and (:vault required-paths) (contains? settings :vault))
    (update :vault expand-runtime-path environment)
    (and (:index required-paths) (contains? settings :index))
    (update :index expand-runtime-path environment)
    (and (:index-root required-paths) (contains? settings :index-root))
    (update :index-root expand-runtime-path environment)
    (:index-path required-paths) (expand-selected-index-path environment)))

(defn read-settings!
  ([public-path local-path environment]
   (read-settings! public-path local-path environment #{:vault :index :index-root}))
  ([public-path local-path environment required-paths]
   (expand-required-paths (merged (read-settings-file! public-path)
                                  (read-settings-file! local-path))
                          environment
                          required-paths)))

(defn load-settings!
  ([] (load-settings! #{:vault :index :index-root}))
  ([required-paths]
   (read-settings! (.toPath (io/file "config.edn"))
                   (.toPath (io/file "config.local.edn"))
                   {"HERMES_HOME" (System/getenv "HERMES_HOME")
                    "HOME" (System/getenv "HOME")}
                   required-paths)))
