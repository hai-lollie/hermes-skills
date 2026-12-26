(ns proton-pass.plugin.pass-cli
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
            [proton-pass.logic.access :as access]
            [proton-pass.logic.card :as card]))

(defprotocol Credentials
  "Read credential fields from a password manager without printing them."
  (field! [credentials item-field reason] "Read one field of one item for a stated reason.")
  (one-time-code! [credentials item reason] "Generate the login's current one-time code.")
  (login-urls! [credentials item reason] "Read only the website URLs of a login item.")
  (card! [credentials item reason] "Read only a card item's last four digits and security code."))

(defn- session-environment
  "Return the environment that isolates this agent's pass-cli session."
  [{:keys [session-dir]}]
  {"PROTON_PASS_SESSION_DIR" session-dir})

(defn- run-pass-cli!
  "Run pass-cli with the isolated session environment plus extra variables."
  [{:keys [settings effects]} arguments extra-environment]
  ((:run-command! effects) {:arguments arguments
                            :environment (merge (session-environment settings) extra-environment)}))

(defn- session-active?!
  "Tell whether pass-cli reports an active session."
  [credentials]
  (zero? (:exit (run-pass-cli! credentials ["info"] {}))))

(defn- renew-session!
  "Log out stale state, then log in with the stored token passed only by environment."
  [{:keys [settings effects] :as credentials}]
  (run-pass-cli! credentials ["logout" "--force"] {})
  (let [token ((:read-secret! effects) (:pat-entry settings))]
    (run-pass-cli! credentials ["login"] {"PROTON_PASS_PERSONAL_ACCESS_TOKEN" token})))

(defn- confirm-renewed-session!
  "Refuse when a renewal did not restore an active pass-cli session."
  [credentials]
  (when-not (session-active?! credentials)
    (throw (ex-info "Proton Pass session is unavailable" {:reason :session-unavailable}))))

(defn ensure-session!
  "Keep an active pass-cli session, renewing it once from the stored token when it expired."
  [credentials]
  (if (session-active?! credentials)
    :active
    (do (renew-session! credentials)
        (confirm-renewed-session! credentials)
        :renewed)))

(defn- read-with-renewal!
  "Run one item command, renewing the session once and retrying once after a failure."
  [credentials arguments reason]
  (let [environment {"PROTON_PASS_AGENT_REASON" reason}
        answered? #(or (zero? (:exit %)) (access/field-missing? %))
        first-attempt (run-pass-cli! credentials arguments environment)]
    (if (answered? first-attempt)
      first-attempt
      (do (renew-session! credentials)
          (confirm-renewed-session! credentials)
          (let [second-attempt (run-pass-cli! credentials arguments environment)]
            (when-not (answered? second-attempt)
              (throw (ex-info "Proton Pass could not read the item field"
                              {:reason :credential-unavailable :exit (:exit second-attempt)})))
            second-attempt)))))

(defn- audited-read!
  "Validate the reason, keep a session and run one item command with renewal."
  [{:keys [settings] :as credentials} arguments reason]
  (let [audited-reason (access/access-reason reason (:reason-max-length settings))]
    (ensure-session! credentials)
    (read-with-renewal! credentials arguments audited-reason)))

(defrecord PassCli [settings effects]
  Credentials
  (field! [this item-field reason]
    (let [outcome (audited-read! this (access/field-request item-field) reason)]
      (when-not (access/field-missing? outcome)
        (str/trim-newline (:out outcome)))))
  (one-time-code! [this item reason]
    (access/one-time-code (json/read-str (:out (audited-read! this (access/one-time-code-request item) reason)))))
  (login-urls! [this item reason]
    (access/login-urls (json/read-str (:out (audited-read! this (access/item-request item) reason)))))
  (card! [this item reason]
    (card/saved-card (json/read-str (:out (audited-read! this (access/item-request item) reason))))))

(defn pass-cli
  "Build pass-cli credentials from settings and injected command effects."
  [settings effects]
  (->PassCli settings effects))

(defn- listing!
  "Run one listing command in the active session and parse its JSON output."
  [credentials arguments]
  (ensure-session! credentials)
  (let [{:keys [exit out]} (run-pass-cli! credentials arguments {})]
    (when-not (zero? exit)
      (throw (ex-info "Proton Pass could not list the requested entries" {:reason :listing-unavailable :exit exit})))
    (json/read-str out)))

(defn discover!
  "List vault names, or one vault's item titles and types, without reading any secret."
  [credentials vault]
  (if vault
    {:vault vault
     :items (access/item-summaries (listing! credentials ["item" "list" "--vault-name" vault "--output" "json"]))}
    {:vaults (access/vault-names (listing! credentials ["vault" "list" "--output" "json"]))}))
