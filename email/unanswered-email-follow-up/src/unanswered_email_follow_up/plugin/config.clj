(ns unanswered-email-follow-up.plugin.config
  (:require [clojure.edn :as edn]
            [clojure.string :as str]))

(defn- expand-runtime-path!
  "Expand Hermes and home placeholders using the current environment."
  [path]
  (let [hermes-home (or (System/getenv "HERMES_HOME")
                        (str (System/getenv "HOME") "/.hermes"))]
    (-> path
        (str/replace "${HERMES_HOME}" hermes-home)
        (str/replace "${HOME}" (System/getenv "HOME")))))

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
