(ns todoist-weekly-deadlines.plugin.cli
  (:require [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [todoist-weekly-deadlines.logic.command :as command]
            [todoist-weekly-deadlines.logic.settings :as settings]
            [todoist-weekly-deadlines.plugin.strategies :as strategies])
  (:import [java.io File IOException PushbackReader StringReader]
           [java.nio.file Files LinkOption]
           [java.time Instant]))

(defn- refuse!
  "Stop with a reason that the command explains."
  [reason]
  (throw (ex-info (command/explanations reason) {:refused reason})))

(defn- only-map!
  "The one map that a reader finds in a text and nothing after it, or a refusal."
  [read-next! ^String text reason]
  (let [source (PushbackReader. (StringReader. text) 64)
        end (Object.)
        [found after] (try
                        [(read-next! source end) (read-next! source end)]
                        (catch Exception _ nil))]
    (if (and (map? found) (identical? end after)) found (refuse! reason))))

(defn- settings-in!
  "The map a settings file holds."
  [^File file]
  (only-map! #(edn/read {:eof %2} %1) (try (slurp file) (catch IOException _ "")) :unreadable-settings))

(defn- input!
  "The JSON object on standard input."
  []
  (only-map! #(json/read %1 :eof-error? false :eof-value %2 :key-fn keyword) (slurp *in*) :unreadable-input))

(defn hermes-home!
  "The home of Hermes, which HERMES_HOME may name."
  []
  (let [named (System/getenv "HERMES_HOME")]
    (if (str/blank? named)
      (str (System/getenv "HOME") "/.hermes")
      named)))

(defn- there?
  "Tell whether a file exists, a link to a missing one included."
  [^File file]
  (Files/exists (.toPath file) (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])))

(defn load-settings!
  "The public settings with config.local.edn laid over them and the Hermes home filled in."
  [^File config-file hermes-home]
  (let [local-file (io/file (.getParentFile (.getAbsoluteFile config-file)) "config.local.edn")
        found (settings/merged (settings-in! config-file) (when (there? local-file) (settings-in! local-file)))]
    (cond-> found
      (string? (:skill-steer found)) (update :skill-steer str/replace "${HERMES_HOME}" hermes-home))))

(defn- outcome!
  "Answer a command line with the settings beside a file."
  [beside-file command-line]
  (try
    (let [{:keys [command refused] :as request} (command/request command-line)
          config-file (io/file (.getParentFile (.getAbsoluteFile (io/file beside-file))) "config.edn")]
      (command/answer (when-not (or refused (= :help command)) (load-settings! config-file (hermes-home!)))
                      strategies/all
                      (Instant/now)
                      request
                      (when (#{:queries :card} command) (input!))))
    (catch clojure.lang.ExceptionInfo refusal
      (ex-data refusal))))

(defn main!
  "Run a command line beside a config file and print its answer; a refusal exits with 1."
  [beside-file command-line]
  (let [{:keys [refused help] :as outcome} (outcome! beside-file command-line)
        printed #(json/write-str % :escape-slash false :escape-unicode false)]
    (cond
      help (println help)
      refused (do (binding [*out* *err*]
                    (println (printed (assoc outcome :explanation (command/explanations refused)))))
                  (System/exit 1))
      :else (println (printed outcome)))))
