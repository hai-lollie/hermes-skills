(ns email-reader.plugin.config
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.walk :as walk]
            [email-reader.plugin.providers :as providers]))

(defn- merged
  "Local settings merged into public ones without discarding nested public siblings."
  [public-settings local-settings]
  (merge-with (fn [public-value local-value]
                (if (and (map? public-value) (map? local-value))
                  (merged public-value local-value)
                  local-value))
              public-settings local-settings))

(defn- hermes-home
  "The Hermes home directory from the environment, defaulting to ~/.hermes."
  []
  (or (System/getenv "HERMES_HOME")
      (str (System/getProperty "user.home") "/.hermes")))

(defn settings!
  "The reader settings: config.edn with its sibling config.local.edn merged in and ${HERMES_HOME} expanded."
  ([config-file]
   (settings! config-file (hermes-home)))
  ([config-file home]
   (let [public-file (io/file config-file)
         local-file (io/file (.getParentFile public-file) "config.local.edn")
         local-settings (when (.exists local-file) (edn/read-string (slurp local-file)))]
     (walk/postwalk #(if (string? %) (str/replace % "${HERMES_HOME}" home) %)
                    (merged (edn/read-string (slurp public-file)) local-settings)))))

(defn configured-provider
  "The descriptor and implementation of the provider configured under this id."
  [settings provider-id]
  (let [descriptor (get-in settings [:providers provider-id])]
    (when-not descriptor
      (throw (ex-info "Mail provider is not configured" {:provider provider-id})))
    (let [descriptor (assoc descriptor :id provider-id)]
      {:descriptor descriptor
       :provider (providers/mail-provider descriptor settings)})))
