(ns obsidian.plugin.cli
  (:require [obsidian.logic.pointers :as pointers]
            [obsidian.plugin.config :as config])
  (:import [java.nio.file Paths]))

(def ^:private usage
  "Usage: obsidian validate-config | resolve NOTE | pointer TOPIC DATE NOTE")

(defn run-command! [settings [command & args]]
  (case command
    "validate-config"
    (if (empty? args)
      {:exit 0
       :output (pr-str {:valid true
                        :private-directories (count (:private-directories settings))
                        :maps (count (:maps settings))})}
      {:exit 2 :output usage})

    "resolve"
    (if (= 1 (count args))
      {:exit 0
       :output (pointers/resolve-note-path (:vault settings) (first args))}
      {:exit 2 :output usage})

    "pointer"
    (if (= 3 (count args))
      {:exit 0
       :output (pointers/pointer-line (zipmap [:topic :date :path] args))}
      {:exit 2 :output usage})

    {:exit 2 :output usage}))

(defn main! [args environment]
  (let [public-path (Paths/get (get environment "OBSIDIAN_CONFIG" "config.edn")
                               (into-array String []))
        local-path (Paths/get (get environment "OBSIDIAN_CONFIG_LOCAL" "config.local.edn")
                              (into-array String []))
        settings (config/read-settings! public-path local-path environment)
        answer (run-command! settings args)]
    (println (:output answer))
    (:exit answer)))

(defn -main [& args]
  (System/exit (main! args (System/getenv))))
