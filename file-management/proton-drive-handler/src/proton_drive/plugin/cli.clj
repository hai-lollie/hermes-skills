(ns proton-drive.plugin.cli
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.walk :as walk]
            [proton-drive.plugin.drive-cli :as drive-cli]
            [proton-drive.plugin.handler :as drive]
            [proton-drive.plugin.leftovers :as leftovers]
            [proton-drive.plugin.process :as process]))

(def ^:private default-settings
  {:override false
   :effects-provider :drive-cli
   :drive-cli {:command "proton-drive" :credentials-store "pass" :remote-prefix "/my-files" :timeout-ms 600000}
   :sign-in {:provider :proton-pass}})

(def ^:private default-cleanup-retry {:command "hermes" :deliver "origin" :after-minutes 60})

(def ^:private schedule-timeout-ms 60000)

(defn- deep-merge
  "Merge nested maps so an override keeps the sibling keys it does not name."
  [base override]
  (merge-with (fn [base-value override-value]
                (if (and (map? base-value) (map? override-value))
                  (deep-merge base-value override-value)
                  override-value))
              base override))

(defn load-settings!
  "Load configuration, deep-merge config.local.edn and expand ${HERMES_HOME}."
  [config-path]
  (let [config-file (.getAbsoluteFile (io/file config-path))
        local-file (io/file (.getParentFile config-file) "config.local.edn")
        hermes-home (or (System/getenv "HERMES_HOME")
                        (str (System/getProperty "user.home") "/.hermes"))
        public-settings (edn/read-string (slurp config-file))
        local-settings (when (.exists local-file) (edn/read-string (slurp local-file)))]
    (walk/postwalk #(if (string? %) (str/replace % "${HERMES_HOME}" hermes-home) %)
                   (deep-merge public-settings local-settings))))

(defn- run-command-with!
  "Run one handler command with the given Drive effects."
  [{:keys [command local-path remote-path]} settings effects]
  (let [handler (drive/handler settings effects)]
    (case command
      (:plan :upload) (drive/upload-file! handler local-path remote-path)
      :list (drive/list-files! handler remote-path)
      :download (drive/download-file! handler remote-path local-path)
      (throw (ex-info "Unknown command. Use plan, upload, list or download." {:command command})))))

(defn- with-sign-in
  "Name the configured sign-in provider on a browser plan."
  [outcome {:keys [sign-in]}]
  (if (and sign-in (map? outcome) (= :browser-required (:action outcome)))
    (assoc outcome :sign-in sign-in)
    outcome))

(defn- drive-cli-outcome!
  "Run through the Drive CLI, falling back to the browser plan when the CLI is unavailable."
  [request {:keys [override drive-cli runtime-dir] :as settings} run-command!]
  (let [run-command! (or run-command! (process/command-runner! (:command drive-cli) (:timeout-ms drive-cli)))
        cli-settings (assoc drive-cli :override override :staging-dir (some-> runtime-dir (str "/staging")))]
    (try
      (run-command-with! request settings (drive-cli/drive-cli-effects! cli-settings run-command!))
      (catch clojure.lang.ExceptionInfo refusal
        (let [{:keys [reason leftover]} (ex-data refusal)]
          (if (= :drive-cli-unavailable reason)
            (cond-> (assoc (try
                             (run-command-with! request settings {})
                             (catch Throwable failure
                               (throw (drive/naming-leftover failure leftover))))
                           :fallback {:from :drive-cli :reason :drive-cli-unavailable})
              leftover (assoc :leftover leftover))
            (throw refusal)))))))

(defn- with-leftover-report!
  "Settings whose uploads report, announce and retry a private copy that stays behind."
  [{:keys [cleanup-retry] :as settings} schedule-command!]
  (when (and cleanup-retry (not (map? cleanup-retry)))
    (throw (ex-info "Set :cleanup-retry in config.local.edn to a map, or leave it out"
                    {:reason :invalid-cleanup-retry})))
  (let [retry (when cleanup-retry (merge default-cleanup-retry cleanup-retry))
        schedule-command! (or schedule-command! (process/command-runner! (:command retry) schedule-timeout-ms))]
    (assoc settings :on-leftover! #(leftovers/report-leftover! retry schedule-command! %))))

(defn main!
  "Run a Proton Drive command or clean-up through the configured provider."
  [{:keys [command settings effects run-command! schedule-command! config leftover-path] :as request}]
  (let [outcome (if (= :clean-up command)
                  (leftovers/clean-up! leftover-path)
                  (let [settings (-> (deep-merge default-settings
                                                 (or settings (load-settings! (or config "config.edn"))))
                                     (with-leftover-report! schedule-command!))]
                    (-> (cond
                          (or effects (= :plan command)) (run-command-with! request settings effects)
                          (= :browser (:effects-provider settings)) (run-command-with! request settings {})
                          :else (drive-cli-outcome! request settings run-command!))
                        (with-sign-in settings))))]
    (println (pr-str outcome))
    outcome))
