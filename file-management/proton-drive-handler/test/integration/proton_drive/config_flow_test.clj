(ns proton-drive.config-flow-test
  (:require [babashka.process :as process]
            [clojure.edn :as edn]
            [proton-drive.plugin.cli :as cli]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- drive-tripwire
  "Refuse any Drive CLI command, because configuration tests must never reach Proton Drive."
  [_request]
  (throw (ex-info "Tests must not reach Proton Drive" {:reason :drive-tripwire})))

(defflow explicit-config-loads-and-expands-runtime-paths-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "proton-config" (make-array FileAttribute 0)))
                 config-path (str workspace "/config.edn")
                 local-path (str workspace "/invoice.pdf")]
             (spit config-path (pr-str {:root "CustomRoot" :runtime-dir "${HERMES_HOME}/custom"}))
             (spit local-path "abc")
             {:config-path config-path :local-path local-path}))}
  (flow/flow "an explicit config loads and expands HERMES_HOME"
             [config-path (flow/get-state :config-path)
              local-path (flow/get-state :local-path)
              loaded (flow/invoke #(cli/load-settings! config-path))
              outcome (flow/invoke #(cli/main! {:command :plan
                                                :config config-path
                                                :run-command! drive-tripwire
                                                :local-path local-path
                                                :remote-path "2026/health/invoice.pdf"}))]
             (match? {:root "CustomRoot"
                      :runtime-dir (str (or (System/getenv "HERMES_HOME")
                                            (str (System/getProperty "user.home") "/.hermes"))
                                        "/custom")}
                     loaded)
             (match? {:action :browser-required :remote-path "CustomRoot/2026/health/invoice.pdf"}
                     outcome)))

(defn- runtime-dir-in-environment!
  "The :runtime-dir that load-settings! resolves in a separate JVM with this environment."
  [config-path environment]
  (let [program (pr-str `(do (require 'proton-drive.plugin.cli)
                             (prn (:runtime-dir (proton-drive.plugin.cli/load-settings! ~config-path)))))
        outcome (process/shell {:out :string :err :string :continue true
                                :env (merge {"PATH" (System/getenv "PATH")} environment)}
                               (str (System/getProperty "java.home") "/bin/java")
                               "-cp" (System/getProperty "java.class.path") "clojure.main" "-e" program)]
    (when (zero? (:exit outcome))
      (edn/read-string (:out outcome)))))

(defflow hermes-home-placeholder-follows-the-environment-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "proton-hermes-home" (make-array FileAttribute 0)))
                 config-path (str workspace "/config.edn")]
             (spit config-path (pr-str {:root "Invoices" :runtime-dir "${HERMES_HOME}/proton-drive"}))
             {:config-path config-path}))}
  (flow/flow "HERMES_HOME wins when it is set; without it the placeholder is .hermes in the user's home"
             [config-path (flow/get-state :config-path)
              configured (flow/invoke #(runtime-dir-in-environment! config-path {"HERMES_HOME" "/srv/hermes"}))
              fallback (flow/invoke #(runtime-dir-in-environment! config-path {}))]
             (match? {:configured "/srv/hermes/proton-drive"
                      :fallback (str (System/getProperty "user.home") "/.hermes/proton-drive")}
                     {:configured configured :fallback fallback})))

(defflow default-config-isolated-from-local-overrides-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "proton-default-config" (make-array FileAttribute 0)))
                 config-path (str workspace "/config.edn")]
             (spit config-path (pr-str {:root "Invoices" :override false :effects-provider :browser}))
             {:config-path config-path}))}
  (flow/flow "the default root is read without any local override file"
             [config-path (flow/get-state :config-path)
              outcome (flow/invoke #(cli/main! {:command :list
                                                :config config-path
                                                :run-command! drive-tripwire
                                                :remote-path "2026"}))]
             (match? {:action :browser-required :operation :list :path "Invoices/2026"}
                     outcome)))

(defflow shipped-config-is-generic-and-defaults-to-drive-cli-flow
  (flow/flow "the published configuration selects the Drive CLI and holds no personal values"
             [shipped (flow/invoke #(edn/read-string (slurp "config.edn")))]
             (match? {:override false
                      :effects-provider :drive-cli
                      :drive-cli {:command "proton-drive" :credentials-store "pass" :remote-prefix "/my-files"}
                      :sign-in {:provider :proton-pass}
                      :personal-keys []}
                     (assoc shipped :personal-keys (filterv some? [(find shipped :root)
                                                                   (find (:sign-in shipped) :vault)
                                                                   (find (:sign-in shipped) :item)])))))

(defflow example-local-config-names-every-personal-setting-flow
  (flow/flow "the example local configuration shows the personal keys with placeholders"
             [example (flow/invoke #(edn/read-string (slurp "config.local.example.edn")))]
             (match? {:root "<Drive folder>"
                      :sign-in {:vault "<Proton Pass vault>" :item "<Proton login item>"}}
                     example)))

(defflow missing-root-is-refused-before-touching-drive-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "proton-missing-root" (make-array FileAttribute 0)))
                 local-path (str workspace "/invoice.pdf")]
             (spit local-path "abc")
             {:local-path local-path}))}
  (flow/flow "an unconfigured Drive folder is a clear refusal, not a guessed default"
             [local-path (flow/get-state :local-path)
              refusal (flow/invoke #(try (cli/main! {:command :upload
                                                     :settings {:override false}
                                                     :run-command! drive-tripwire
                                                     :local-path local-path
                                                     :remote-path "2026/invoice.pdf"})
                                         (catch clojure.lang.ExceptionInfo e
                                           {:message (ex-message e) :data (ex-data e)})))]
             (match? {:message "Set :root in config.local.edn to the Proton Drive folder to use"
                      :data {:reason :missing-root}}
                     refusal)))
