(ns obsidian.plugin.config
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [obsidian.logic.pointers :as pointers])
  (:import [java.nio.file Files LinkOption Paths]))

(defn- read-settings-file! [path]
  (when (Files/exists path (make-array LinkOption 0))
    (edn/read-string (slurp (.toFile path)))))

(defn- merged [public-settings local-settings]
  (merge-with (fn [public-value local-value]
                (if (and (map? public-value) (map? local-value))
                  (merged public-value local-value)
                  local-value))
              public-settings local-settings))

(defn expand-runtime-path [path environment]
  (let [home (get environment "HOME")
        hermes-home (or (let [value (get environment "HERMES_HOME")]
                          (when-not (str/blank? value) value))
                        (when home (str home "/.hermes")))]
    (when (and (string? path)
               (str/includes? path "${HERMES_HOME}")
               (nil? hermes-home))
      (throw (ex-info "HERMES_HOME or HOME is required by a configured runtime path"
                      {:path path})))
    (if (and (string? path) hermes-home)
      (str/replace path "${HERMES_HOME}" hermes-home)
      path)))

(defn- absolute-path? [value]
  (and (string? value)
       (not (str/blank? value))
       (.isAbsolute (Paths/get value (make-array String 0)))))

(defn- relative-directory? [value]
  (and (string? value)
       (not (str/blank? value))
       (not (str/starts-with? value "/"))
       (not (str/includes? value "\\"))
       (every? #(not (contains? #{"" "." ".."} %))
               (str/split value #"/" -1))))

(defn validate-settings [settings]
  (when-not (map? settings)
    (throw (ex-info "Settings must be an EDN map" {:settings settings})))
  (doseq [root-key [:vault :shared-memory-root]]
    (when-not (absolute-path? (get settings root-key))
      (throw (ex-info "Configured roots must be absolute paths"
                      {:key root-key :value (get settings root-key)}))))
  (let [directories (:private-directories settings)]
    (when-not (and (vector? directories)
                   (every? relative-directory? directories))
      (throw (ex-info "Private directories must be a vector of relative directories"
                      {:private-directories directories}))))
  (let [maps (:maps settings)]
    (when-not (and (map? maps)
                   (every? (fn [[label path]]
                             (and (keyword? label) (pointers/note-path? path)))
                           maps))
      (throw (ex-info "Maps must connect keyword labels to Markdown note paths"
                      {:maps maps}))))
  (doseq [note-key [:agent-access-note :private-entry-note]]
    (when-not (pointers/note-path? (get settings note-key))
      (throw (ex-info "Configured access notes must be Markdown note paths"
                      {:key note-key :value (get settings note-key)}))))
  settings)

(defn read-settings! [public-path local-path environment]
  (let [settings (merged (read-settings-file! public-path)
                         (read-settings-file! local-path))]
    (validate-settings
     (-> settings
         (update :vault expand-runtime-path environment)
         (update :shared-memory-root expand-runtime-path environment)))))
