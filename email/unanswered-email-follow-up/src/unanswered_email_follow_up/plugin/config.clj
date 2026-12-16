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

(def ^:private positive-integer-settings
  [:backfill-chunk-size :incremental-overlap-days])

(defn- validate-positive-integers!
  "Require configured backfill counts to be positive integers."
  [settings]
  (doseq [setting positive-integer-settings
          :when (contains? settings setting)]
    (when-not (pos-int? (get settings setting))
      (throw (ex-info (str setting " must be a positive integer")
                      {:setting setting :value (get settings setting)})))))

(defn load-config!
  "Read config.edn and resolve its runtime paths."
  [path]
  (let [settings (edn/read-string (slurp path))]
    (validate-positive-integers! settings)
    (reduce (fn [expanded setting]
              (if (contains? expanded setting)
                (update expanded setting expand-runtime-path!)
                expanded))
            settings
            [:messages-dir :state-file :backfill-file])))

(defn load-locales!
  "Read every locale rule map declared by the supplied configuration."
  [settings]
  (mapv #(edn/read-string (slurp %)) (:locale-files settings)))
