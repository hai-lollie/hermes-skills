(ns proton-pass.pass-cli-flow-test
  (:require [clojure.java.io :as io]
            [proton-pass.plugin.pass-cli :as pass-cli]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]]))

(def ^:private settings
  {:command "pass-cli"
   :session-dir "/tmp/pass-agent-test"
   :pat-entry "hermes/proton-pass-pat"
   :reason-max-length 300})

(defn- fixture
  "Read one captured pass-cli output fixture."
  [file-name]
  (slurp (io/resource (str "pass-cli/" file-name))))

(defn- scripted-runner!
  "Build a fake pass-cli runner that records requests and answers from a script."
  [calls answer]
  (fn [request]
    (swap! calls conj request)
    (answer request)))

(defflow field-is-read-with-the-reason-in-the-environment-flow
  (flow/flow "an active session reads one field with the audit reason"
             [calls (flow/invoke #(atom []))
              runner (flow/return
                      (scripted-runner! calls
                                        (fn [{[command] :arguments}]
                                          (case command
                                            "info" {:exit 0 :out (fixture "info.json") :err ""}
                                            "item" {:exit 0 :out "owner@example.test\n" :err ""}))))
              credentials (flow/return (pass-cli/pass-cli settings {:run-command! runner}))
              value (flow/invoke #(pass-cli/field! credentials
                                                   {:vault "Agent Vault" :item "Example Login" :field "email"}
                                                   "Sign in to Proton Drive"))]
             (match? {:value "owner@example.test"
                      :calls [{:arguments ["info"]
                               :environment {"PROTON_PASS_SESSION_DIR" "/tmp/pass-agent-test"}}
                              {:arguments ["item" "view" "--vault-name" "Agent Vault" "--item-title" "Example Login"
                                           "--field" "email"]
                               :environment {"PROTON_PASS_SESSION_DIR" "/tmp/pass-agent-test"
                                             "PROTON_PASS_AGENT_REASON" "Sign in to Proton Drive"}}]}
                     {:value value :calls @calls})))

(defn- renewing-answer
  "Answer like pass-cli whose session expired until a login succeeds."
  [logged-in?]
  (fn [{[command] :arguments environment :environment}]
    (case command
      "info" (if @logged-in?
               {:exit 0 :out (fixture "info.json") :err ""}
               {:exit 1 :out "" :err "Error: not logged in"})
      "logout" {:exit 0 :out "" :err ""}
      "login" (do (reset! logged-in? (= "pst_synthetic::key"
                                        (environment "PROTON_PASS_PERSONAL_ACCESS_TOKEN")))
                  {:exit 0 :out "" :err ""})
      "item" {:exit 0 :out "synthetic-password\n" :err ""})))

(defflow expired-session-is-renewed-from-the-stored-token-flow
  (flow/flow "an expired session logs in again with the token in the environment only"
             [calls (flow/invoke #(atom []))
              logged-in? (flow/invoke #(atom false))
              read-entries (flow/invoke #(atom []))
              credentials (flow/return
                           (pass-cli/pass-cli settings
                                              {:run-command! (scripted-runner! calls (renewing-answer logged-in?))
                                               :read-secret! (fn [entry]
                                                               (swap! read-entries conj entry)
                                                               "pst_synthetic::key")}))
              value (flow/invoke #(pass-cli/field! credentials
                                                   {:vault "Agent Vault" :item "Example Login" :field "password"}
                                                   "Sign in to Proton Drive"))]
             (match? {:value "synthetic-password"
                      :read-entries ["hermes/proton-pass-pat"]
                      :commands [["info"] ["logout" "--force"] ["login"] ["info"]
                                 ["item" "view" "--vault-name" "Agent Vault" "--item-title" "Example Login"
                                  "--field" "password"]]
                      :token-in-arguments? false}
                     {:value value
                      :read-entries @read-entries
                      :commands (mapv :arguments @calls)
                      :token-in-arguments? (boolean (some #(some #{"pst_synthetic::key"} (:arguments %))
                                                          @calls))})))

(defn- active-runner!
  "Build a fake pass-cli with an active session whose item commands answer from a function."
  [calls item-answer]
  (scripted-runner! calls
                    (fn [{[command] :arguments :as request}]
                      (case command
                        "info" {:exit 0 :out (fixture "info.json") :err ""}
                        ("logout" "login") {:exit 0 :out "" :err ""}
                        "item" (item-answer request)))))

(defflow blank-reason-is-refused-before-any-command-flow
  (flow/flow "a blank access reason never reaches pass-cli"
             [calls (flow/invoke #(atom []))
              credentials (flow/return
                           (pass-cli/pass-cli settings {:run-command! (active-runner! calls (constantly nil))}))
              refusal (flow/invoke #(try (pass-cli/field! credentials
                                                          {:vault "Agent Vault" :item "Example Login" :field "password"}
                                                          " ")
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
             (match? {:refusal {:reason :missing-access-reason} :calls []}
                     {:refusal refusal :calls @calls})))

(defflow failing-read-is-retried-once-after-renewal-flow
  (flow/flow "a failed read renews the session, retries once, then refuses without output"
             [calls (flow/invoke #(atom []))
              credentials (flow/return
                           (pass-cli/pass-cli settings
                                              {:run-command! (active-runner! calls
                                                                             (constantly {:exit 1 :out ""
                                                                                          :err "secret-ish detail"}))
                                               :read-secret! (constantly "pst_synthetic::key")}))
              refusal (flow/invoke #(try (pass-cli/field! credentials
                                                          {:vault "Agent Vault" :item "Example Login" :field "password"}
                                                          "Sign in to Proton Drive")
                                         (catch clojure.lang.ExceptionInfo e
                                           {:message (ex-message e) :data (ex-data e)})))]
             (match? {:refusal {:message "Proton Pass could not read the item field"
                                :data {:reason :credential-unavailable :exit 1}}
                      :commands [["info"] ["item" "view" "--vault-name" "Agent Vault" "--item-title" "Example Login"
                                           "--field" "password"]
                                 ["logout" "--force"] ["login"] ["info"]
                                 ["item" "view" "--vault-name" "Agent Vault" "--item-title" "Example Login"
                                  "--field" "password"]]
                      :detail-leaked? false}
                     {:refusal refusal
                      :commands (mapv :arguments @calls)
                      :detail-leaked? (boolean (re-find #"secret-ish" (pr-str refusal)))})))

(defflow absent-field-reads-as-nil-without-renewal-flow
  (flow/flow "an empty login field is reported as absent, not as a broken session"
             [calls (flow/invoke #(atom []))
              credentials (flow/return
                           (pass-cli/pass-cli settings
                                              {:run-command! (active-runner!
                                                              calls
                                                              (constantly {:exit 1 :out ""
                                                                           :err (fixture "field-missing.txt")}))}))
              value (flow/invoke #(pass-cli/field! credentials
                                                   {:vault "Agent Vault" :item "Example Login" :field "username"}
                                                   "Fill the sign-in identifier: Proton Drive browser fallback"))]
             (match? {:value nil
                      :commands [["info"] ["item" "view" "--vault-name" "Agent Vault" "--item-title" "Example Login"
                                           "--field" "username"]]}
                     {:value value :commands (mapv :arguments @calls)})))

(defflow failed-renewal-is-refused-after-one-login-flow
  (flow/flow "a read failure renews once; a renewal that does not restore the session is refused"
             [calls (flow/invoke #(atom []))
              credentials (flow/return
                           (pass-cli/pass-cli settings
                                              {:run-command! (scripted-runner!
                                                              calls
                                                              (fn [{[command] :arguments}]
                                                                (case command
                                                                  "info" (if (some #{["login"]} (map :arguments @calls))
                                                                           {:exit 1 :out "" :err "Error: not logged in"}
                                                                           {:exit 0 :out (fixture "info.json") :err ""})
                                                                  ("logout" "login") {:exit 0 :out "" :err ""}
                                                                  "item" {:exit 1 :out ""
                                                                          :err "Error: session expired"})))
                                               :read-secret! (constantly "pst_synthetic::key")}))
              refusal (flow/invoke #(try (pass-cli/field! credentials
                                                          {:vault "Agent Vault" :item "Example Login" :field "password"}
                                                          "Sign in to Proton Drive")
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
             (match? {:refusal {:reason :session-unavailable}
                      :logins 1}
                     {:refusal refusal
                      :logins (count (filter #{["login"]} (map :arguments @calls)))})))

(defflow absent-field-after-renewal-reads-as-nil-flow
  (flow/flow "an empty field reported by the retried read keeps the username-to-email fallback"
             [calls (flow/invoke #(atom []))
              credentials (flow/return
                           (pass-cli/pass-cli settings
                                              {:run-command! (active-runner!
                                                              calls
                                                              (fn [_request]
                                                                (if (some #{["login"]} (map :arguments @calls))
                                                                  {:exit 1 :out "" :err (fixture "field-missing.txt")}
                                                                  {:exit 1 :out "" :err "Error: session expired"})))
                                               :read-secret! (constantly "pst_synthetic::key")}))
              value (flow/invoke #(pass-cli/field! credentials
                                                   {:vault "Agent Vault" :item "Example Login" :field "username"}
                                                   "Fill the sign-in identifier: Proton Drive browser fallback"))]
             (match? {:value nil :logins 1}
                     {:value value :logins (count (filter #{["login"]} (map :arguments @calls)))})))

(defflow one-time-code-comes-from-the-login-totp-flow
  (flow/flow "the current login one-time code is generated with the audit reason"
             [calls (flow/invoke #(atom []))
              credentials (flow/return
                           (pass-cli/pass-cli settings
                                              {:run-command! (active-runner! calls
                                                                             (constantly {:exit 0
                                                                                          :out (fixture "totp.json")
                                                                                          :err ""}))}))
              code (flow/invoke #(pass-cli/one-time-code! credentials {:vault "Agent Vault" :item "Example Login"}
                                                          "Two-factor step of Proton Drive sign-in"))]
             (match? {:code "123456"
                      :request {:arguments ["item" "totp" "--vault-name" "Agent Vault" "--item-title" "Example Login"
                                            "--output" "json"]
                                :environment {"PROTON_PASS_AGENT_REASON" "Two-factor step of Proton Drive sign-in"}}}
                     {:code code :request (last @calls)})))

(defflow login-origins-are-read-without-returning-secrets-flow
  (flow/flow "only the item's website URLs leave the item view"
             [calls (flow/invoke #(atom []))
              credentials (flow/return
                           (pass-cli/pass-cli settings
                                              {:run-command! (active-runner!
                                                              calls
                                                              (constantly {:exit 0
                                                                           :out (fixture "item-view.json")
                                                                           :err ""}))}))
              urls (flow/invoke #(pass-cli/login-urls! credentials {:vault "Agent Vault" :item "Example Login"}
                                                       "Check the sign-in page origin before filling"))]
             (match? {:urls ["https://account.proton.me" "https://proton.com"]
                      :arguments ["item" "view" "--vault-name" "Agent Vault" "--item-title" "Example Login"
                                  "--output" "json"]
                      :secret-returned? false}
                     {:urls urls
                      :arguments (:arguments (last @calls))
                      :secret-returned? (boolean (re-find #"synthetic-password|otpauth" (pr-str urls)))})))

(defflow card-is-read-through-the-audited-item-view-flow
  (flow/flow "a card item is read with the audit reason and reduced to its ending and security code"
             [calls (flow/invoke #(atom []))
              credentials (flow/return
                           (pass-cli/pass-cli settings
                                              {:run-command! (active-runner!
                                                              calls
                                                              (constantly {:exit 0
                                                                           :out (fixture "card-view.json")
                                                                           :err ""}))}))
              card (flow/invoke #(pass-cli/card! credentials {:vault "Agent Vault" :item "Example Card"}
                                                 "Fill the card security code: checkout"))]
             (match? {:card {:ending "1111" :security-code "123"}
                      :request {:arguments ["item" "view" "--vault-name" "Agent Vault" "--item-title" "Example Card"
                                            "--output" "json"]
                                :environment {"PROTON_PASS_AGENT_REASON" "Fill the card security code: checkout"}}
                      :number-returned? false}
                     {:card card
                      :request (last @calls)
                      :number-returned? (boolean (re-find #"4111" (pr-str card)))})))
