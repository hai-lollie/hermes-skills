(ns proton-pass.cli-flow-test
  (:require [clojure.java.io :as io]
            [proton-pass.plugin.cli :as cli]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(def ^:private settings
  {:command "pass-cli" :session-dir "/tmp/pass-agent-test" :pat-entry "hermes/proton-pass-pat"
   :timeout-ms 1000 :reason-max-length 300})

(defn- fixture
  "Read one captured pass-cli output fixture."
  [file-name]
  (slurp (io/resource (str "pass-cli/" file-name))))

(defn- pass-cli-answer
  "Answer like an active pass-cli session holding the synthetic Proton item."
  [{[command _ & options] :arguments}]
  (case command
    "info" {:exit 0 :out (fixture "info.json") :err ""}
    "item" (cond
             (some #{"json"} options) {:exit 0 :out (fixture "item-view.json") :err ""}
             :else {:exit 0 :out "synthetic-password\n" :err ""})))

(defflow status-reports-an-active-session-flow
  (flow/flow "status checks the session without reading any item"
             [outcome (flow/invoke #(cli/main! {:command :status :settings settings
                                                :effects {:run-command! pass-cli-answer}}))]
             (match? {:session :active} outcome)))

(defn- fake-proton-page
  "Build a fake DevTools page showing the sign-in form that records commands."
  [typed]
  (fn [method params]
    (swap! typed conj method)
    (case method
      "Page.getFrameTree" {:frameTree {:frame {:id "main-frame" :url "https://account.proton.me/login"}}}
      "Page.createIsolatedWorld" {:executionContextId 100}
      "Runtime.evaluate" (if (= 100 (:contextId params))
                           {:result {:objectId "document-0"}}
                           (throw (ex-info "Only the isolated world may touch the document" {:params params})))
      "DOM.getDocument" {:root {:nodeId 1}}
      "DOM.querySelector" {:nodeId 7}
      "Runtime.callFunctionOn" {:result {:value {:status "filled"}}})))

(defflow fill-types-into-the-page-at-the-requested-origin-flow
  (flow/flow "fill opens the page at the requested origin and reports only the step"
             [chosen (flow/invoke #(atom nil))
              typed (flow/invoke #(atom []))
              outcome (flow/invoke
                       #(cli/main! {:command :fill :settings settings
                                    :vault "Agent Vault" :item "Example Login" :step :password :selector "#password"
                                    :page-origin "https://account.proton.me"
                                    :purpose "Proton Drive browser fallback"
                                    :effects {:run-command! pass-cli-answer
                                              :with-page! (fn [page-url-matches? work]
                                                            (reset! chosen
                                                                    (mapv page-url-matches?
                                                                          ["https://account.proton.me/login"
                                                                           "https://drive.proton.me/"]))
                                                            (work (fake-proton-page typed)))}}))]
             (match? {:outcome {:filled :password :selector "#password"}
                      :chosen [true false]
                      :last-command "Runtime.callFunctionOn"}
                     {:outcome outcome :chosen @chosen :last-command (last @typed)})))

(defflow local-config-deep-merges-and-expands-hermes-home-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "proton-pass-config" (make-array FileAttribute 0)))]
             (spit (str workspace "/config.edn")
                   (pr-str {:command "pass-cli" :session-dir "${HERMES_HOME}/pass-cli-session"
                            :timeout-ms 30000 :reason-max-length 300}))
             (spit (str workspace "/config.local.edn") (pr-str {:timeout-ms 5000}))
             {:config-path (str workspace "/config.edn")}))}
  (flow/flow "a local override changes one key and keeps the public siblings"
             [config-path (flow/get-state :config-path)
              loaded (flow/invoke #(cli/load-settings! config-path))]
             (match? {:command "pass-cli" :timeout-ms 5000 :reason-max-length 300
                      :session-dir (str (or (System/getenv "HERMES_HOME")
                                            (str (System/getProperty "user.home") "/.hermes"))
                                        "/pass-cli-session")}
                     loaded)))

(defn- discovery-answer
  "Answer like an active pass-cli session listing synthetic vaults and items."
  [calls]
  (fn [{[command subcommand] :arguments :as request}]
    (swap! calls conj request)
    (case [command subcommand]
      ["info" nil] {:exit 0 :out (fixture "info.json") :err ""}
      ["vault" "list"] {:exit 0 :out (fixture "vault-list.json") :err ""}
      ["item" "list"] {:exit 0 :out (fixture "item-list.json") :err ""})))

(defflow discover-lists-vault-names-in-the-skill-session-flow
  (flow/flow "discovery runs in the configured session and returns only vault names"
             [calls (flow/invoke #(atom []))
              outcome (flow/invoke #(cli/main! {:command :discover
                                                :settings (assoc settings :session-dir "/tmp/override-session")
                                                :effects {:run-command! (discovery-answer calls)}}))]
             (match? {:outcome {:vaults ["Agent Vault" "Shared"]}
                      :sessions #{"/tmp/override-session"}
                      :ids-leaked? false}
                     {:outcome outcome
                      :sessions (set (map #(get-in % [:environment "PROTON_PASS_SESSION_DIR"]) @calls))
                      :ids-leaked? (boolean (re-find #"SYNTHETIC" (pr-str outcome)))})))

(defflow discover-lists-item-titles-and-types-of-one-vault-flow
  (flow/flow "discovery of one vault returns item titles and types, never ids or secrets"
             [calls (flow/invoke #(atom []))
              outcome (flow/invoke #(cli/main! {:command :discover :vault "Agent Vault" :settings settings
                                                :effects {:run-command! (discovery-answer calls)}}))]
             (match? {:outcome {:vault "Agent Vault"
                                :items [{:title "Example Login" :type "login"} {:title "Example Note" :type "note"}]}
                      :request ["item" "list" "--vault-name" "Agent Vault" "--output" "json"]
                      :ids-leaked? false}
                     {:outcome outcome
                      :request (:arguments (last @calls))
                      :ids-leaked? (boolean (re-find #"SYNTHETIC" (pr-str outcome)))})))
