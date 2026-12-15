(ns unanswered-email-follow-up.plugin.config
  (:require [clojure.edn :as edn]
            [clojure.string :as str]))

(defn expand-runtime-path
  "Expand configured Hermes and HOME placeholders when present."
  [path environment]
  (let [home (get environment "HOME")
        hermes-home (or (get environment "HERMES_HOME")
                        (when home (str home "/.hermes")))]
    (when (and (str/includes? path "${HOME}") (nil? home))
      (throw (ex-info "HOME is required by a configured runtime path" {:path path})))
    (when (and (str/includes? path "${HERMES_HOME}") (nil? hermes-home))
      (throw (ex-info "HERMES_HOME or HOME is required by a configured runtime path" {:path path})))
    (cond-> path
      hermes-home (str/replace "${HERMES_HOME}" hermes-home)
      home (str/replace "${HOME}" home))))

(defn- expand-runtime-path!
  "Expand Hermes and home placeholders using the current environment."
  [path]
  (expand-runtime-path path {"HERMES_HOME" (System/getenv "HERMES_HOME")
                             "HOME" (System/getenv "HOME")}))

(defn load-config!
  "Read config.edn and resolve its runtime paths."
  [path]
  (let [settings (edn/read-string (slurp path))]
    (reduce (fn [expanded setting]
              (update expanded setting expand-runtime-path!))
            settings
            [:messages-dir :state-file])))

(defn load-locales!
  "Read every locale rule map declared by the supplied configuration."
  [settings]
  (mapv #(edn/read-string (slurp %)) (:locale-files settings)))
