(ns proton-pass.plugin.cli
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.walk :as walk]
            [proton-pass.logic.access :as access]
            [proton-pass.plugin.browser-fill :as browser-fill]
            [proton-pass.plugin.card-fill :as card-fill]
            [proton-pass.plugin.devtools :as devtools]
            [proton-pass.plugin.managed-browser :as managed-browser]
            [proton-pass.plugin.pass-cli :as pass-cli]
            [proton-pass.plugin.process :as process]
            [proton-pass.plugin.remote-browser :as remote-browser]))

(defn- deep-merge
  "Merge nested maps so a local override keeps its public siblings."
  [public-settings local-settings]
  (merge-with (fn [public local] (if (and (map? public) (map? local)) (deep-merge public local) local))
              public-settings local-settings))

(defn- hermes-home!
  "Return HERMES_HOME, defaulting to ~/.hermes."
  []
  (or (System/getenv "HERMES_HOME") (str (System/getProperty "user.home") "/.hermes")))

(defn load-settings!
  "Load configuration, deep-merge config.local.edn and expand ${HERMES_HOME}."
  [config-path]
  (let [config-file (.getAbsoluteFile (io/file config-path))
        local-file (io/file (.getParentFile config-file) "config.local.edn")
        public-settings (edn/read-string (slurp config-file))
        local-settings (when (.exists local-file) (edn/read-string (slurp local-file)))
        home (hermes-home!)]
    (walk/postwalk #(if (string? %) (str/replace % "${HERMES_HOME}" home) %)
                   (deep-merge public-settings local-settings))))

(defn- production-effects!
  "Build the real process, password-store and browser effects one request works with."
  [{:keys [command timeout-ms devtools-endpoint] remote-settings :remote-browser} request]
  {:run-command! (process/command-runner! command timeout-ms)
   :read-secret! (process/secret-reader! ["pass" "show"] timeout-ms)
   :with-page! (fn [page-url-matches? work]
                 (cond
                   (contains? request :remote-browser)
                   (remote-browser/with-target! remote-settings (:remote-browser request)
                     (partial devtools/matching-page page-url-matches?) work)

                   devtools-endpoint (devtools/with-page! devtools-endpoint page-url-matches? work)
                   :else (managed-browser/with-page! (hermes-home!) page-url-matches? work)))
   :with-target! (fn [choose-target work]
                   (cond
                     (contains? request :remote-browser)
                     (remote-browser/with-target! remote-settings (:remote-browser request) choose-target work)

                     devtools-endpoint (devtools/with-target! devtools-endpoint (constantly true) choose-target work)
                     :else (managed-browser/with-target! (hermes-home!) choose-target work)))})

(defn- refuse-malformed-origin-rules
  "Refuse malformed origin rules before the browser or the vault is reached."
  [settings]
  (access/origin-rules settings))

(defn- fill!
  "Fill one sign-in step on the open page whose origin matches the request."
  [credentials effects settings {:keys [vault item step selector page-origin purpose]}]
  (refuse-malformed-origin-rules settings)
  ((:with-page! effects)
   #(= page-origin (access/origin-label %))
   (fn [cdp!]
     (browser-fill/fill-sign-in! credentials cdp! (merge {:item {:vault vault :item item} :step step
                                                          :selector selector :purpose purpose}
                                                         (select-keys settings [:origin-rules]))))))

(defn- fill-card-code!
  "Fill a saved card's security code into the checkout's card field from command arguments."
  [credentials effects {:keys [vault item card-ending page-origin field-origin selector purpose]}]
  (card-fill/fill-card-code! credentials effects
                             {:vault vault :item item :card-ending card-ending
                              :page-origins (if (string? page-origin) [page-origin] (vec page-origin))
                              :field-origin field-origin :selector selector :purpose purpose}))

(defn main!
  "Run a Proton Pass status, discovery or password-blind fill command and print the outcome."
  [{:keys [command settings effects config] :as request}]
  (let [settings (or settings (load-settings! (or config "config.edn")))
        effects (or effects (production-effects! settings request))
        credentials (pass-cli/pass-cli settings effects)
        outcome (case command
                  :status {:session (pass-cli/ensure-session! credentials)}
                  :fill (fill! credentials effects settings request)
                  :fill-card-code (fill-card-code! credentials effects request)
                  :discover (pass-cli/discover! credentials (:vault request))
                  (throw (ex-info "Unknown command. Use status, discover, fill or fill-card-code."
                                  {:command command})))]
    (println (pr-str outcome))
    outcome))
