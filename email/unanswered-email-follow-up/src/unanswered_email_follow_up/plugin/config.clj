(ns unanswered-email-follow-up.plugin.config
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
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

(def ^:private optional-positive-integer-settings
  [:unanswered-after-days :report-max-age-days :stuck-read-skip-after-runs :skipped-read-expiry-days])

(defn- validate-positive-integers!
  "Require configured counts to be positive integers; optional ones may also be nil."
  [settings]
  (doseq [setting (concat positive-integer-settings optional-positive-integer-settings)
          :when (contains? settings setting)
          :let [value (get settings setting)]
          :when (not (and (nil? value) (some #{setting} optional-positive-integer-settings)))]
    (when-not (pos-int? value)
      (throw (ex-info (str setting " must be a positive integer")
                      {:setting setting :value value})))))

(def ^:private maximum-days
  "The largest day limit accepted, about 2,700 years, far inside what dates can hold."
  1000000)

(defn- validate-day-limits!
  "Refuse day limits too large to subtract from a date."
  [settings]
  (doseq [setting [:unanswered-after-days :report-max-age-days]
          :let [days (get settings setting)]
          :when (and days (< maximum-days days))]
    (throw (ex-info (str setting " must be at most " maximum-days)
                    {:setting setting :value days}))))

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

(defn load-config!
  "Read config.edn with its config.local.edn override and resolve its runtime paths."
  [path]
  (let [local-file (io/file (config-directory path) "config.local.edn")
        settings (merged (edn/read-string (slurp path))
                         (when (.exists local-file) (edn/read-string (slurp local-file))))]
    (validate-positive-integers! settings)
    (validate-day-limits! settings)
    (cond-> (reduce (fn [expanded setting]
                      (if (contains? expanded setting)
                        (update expanded setting expand-runtime-path!)
                        expanded))
                    settings
                    [:messages-dir :state-file :backfill-file])
      (get-in settings [:mail :reader-config])
      (update-in [:mail :reader-config] #(beside-config path (expand-runtime-path! %))))))

(defn load-locales!
  "Read every locale rule map declared by the supplied configuration."
  [settings]
  (mapv #(edn/read-string (slurp %)) (:locale-files settings)))
