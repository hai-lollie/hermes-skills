(ns todoist-weekly-deadlines.plugin.cli
  (:require [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [todoist-weekly-deadlines.logic.command :as command]
            [todoist-weekly-deadlines.logic.settings :as settings])
  (:import [java.io File IOException]
           [java.time Instant]))

(defn- refuse!
  "Stop with a reason that the command explains."
  [reason]
  (throw (ex-info (command/explanations reason) {:refused reason})))

(defn- settings-in!
  "The map a settings file holds."
  [^File file]
  (let [found (try
                (edn/read-string (slurp file))
                (catch IOException _ nil)
                (catch RuntimeException _ nil))]
    (if (map? found) found (refuse! :unreadable-settings))))

(defn hermes-home!
  "The home of Hermes, which HERMES_HOME may name."
  []
  (let [named (System/getenv "HERMES_HOME")]
    (if (str/blank? named)
      (str (System/getenv "HOME") "/.hermes")
      named)))

(defn load-settings!
  "The public settings with config.local.edn laid over them and the Hermes home filled in."
  [^File config-file hermes-home]
  (let [local-file (io/file (.getParentFile (.getAbsoluteFile config-file)) "config.local.edn")
        found (settings/merged (settings-in! config-file) (when (.exists local-file) (settings-in! local-file)))]
    (cond-> found
      (string? (:skill-steer found)) (update :skill-steer str/replace "${HERMES_HOME}" hermes-home))))

(defn- input!
  "The JSON object on standard input."
  []
  (let [found (try
                (json/read-str (slurp *in*) :key-fn keyword)
                (catch Exception _ nil))]
    (if (map? found) found (refuse! :unreadable-input))))

(defn- outcome!
  "Answer a command line with the settings beside a file."
  [beside-file command-line]
  (try
    (let [{:keys [command] :as request} (command/request command-line)
          config-file (io/file (.getParentFile (.getAbsoluteFile (io/file beside-file))) "config.edn")]
      (command/answer (load-settings! config-file (hermes-home!))
                      (Instant/now)
                      request
                      (when (#{:queries :review :card} command) (input!))))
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
