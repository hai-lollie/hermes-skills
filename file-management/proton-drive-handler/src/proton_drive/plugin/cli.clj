(ns proton-drive.plugin.cli
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.walk :as walk]
            [proton-drive.plugin.handler :as drive]))

(defn- load-settings!
  "Load configuration and an optional config.local.edn override."
  [config-path]
  (let [config-file (.getAbsoluteFile (io/file config-path))
        local-file (io/file (.getParentFile config-file) "config.local.edn")
        hermes-home (or (System/getenv "HERMES_HOME")
                        (str (System/getProperty "user.home") "/.hermes"))
        public-settings (edn/read-string (slurp config-file))
        local-settings (when (.exists local-file) (edn/read-string (slurp local-file)))]
    (walk/postwalk #(if (string? %) (str/replace % "${HERMES_HOME}" hermes-home) %)
                   (merge public-settings local-settings))))

(defn main!
  "Run a Proton Drive plan, upload, listing or download command."
  [{:keys [command settings effects local-path remote-path config]}]
  (let [settings (or settings (load-settings! (or config "config.edn")))
        handler (drive/handler settings (or effects {}))
        outcome (case command
                  :plan (drive/upload-file! handler local-path remote-path)
                  :upload (drive/upload-file! handler local-path remote-path)
                  :list (drive/list-files! handler remote-path)
                  :download (drive/download-file! handler remote-path local-path)
                  (throw (ex-info "Unknown command. Use plan, upload, list or download."
                                  {:command command})))]
    (println (pr-str outcome))
    outcome))
