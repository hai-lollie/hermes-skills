(ns package-tracker.plugin.config
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]))

(defn- expand-runtime-path!
  "Expand Hermes and home placeholders using the current environment."
  [path]
  (let [hermes-home (or (System/getenv "HERMES_HOME")
                        (str (System/getenv "HOME") "/.hermes"))]
    (-> path
        (str/replace "${HERMES_HOME}" hermes-home)
        (str/replace "${HOME}" (System/getenv "HOME")))))

(defn- merged
  "Local settings merged into public ones without discarding nested public siblings."
  [public-settings local-settings]
  (merge-with (fn [public-value local-value]
                (if (and (map? public-value) (map? local-value))
                  (merged public-value local-value)
                  local-value))
              public-settings local-settings))

(defn- config-directory
  "The absolute directory holding a config file."
  [config-file]
  (.getParentFile (.getAbsoluteFile (io/file config-file))))

(defn- beside-config
  "A path relative to the config file's directory, or the path itself when absolute."
  [config-file path]
  (if (.isAbsolute (io/file path))
    path
    (str (.normalize (.toPath (io/file (config-directory config-file) path))))))

(def ^:private documented-lookup-log "${HERMES_HOME}/package-tracker/lookups.json")

(defn load-config!
  "Read config.edn with its config.local.edn override and resolve its runtime paths."
  [path]
  (let [local-file (io/file (config-directory path) "config.local.edn")
        settings (merge {:lookup-log documented-lookup-log}
                        (merged (edn/read-string (slurp path))
                                (when (.exists local-file) (edn/read-string (slurp local-file)))))]
    (cond-> (reduce (fn [expanded setting]
                      (update expanded setting expand-runtime-path!))
                    settings
                    [:messages-dir :state-file :tempfile :lookup-log])
      (get-in settings [:mail :reader-config])
      (update-in [:mail :reader-config] #(beside-config path (expand-runtime-path! %))))))

(defn load-locales!
  "Read every declared locale rule map, each with the user's timezone."
  [{:keys [locale-files schedule]}]
  (mapv #(assoc (edn/read-string (slurp %)) :timezone (:timezone schedule)) locale-files))
