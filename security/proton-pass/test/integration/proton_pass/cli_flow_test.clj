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
  "Build a fake DevTools page showing the Proton sign-in form that records commands."
  [typed]
  (fn [method _params]
    (swap! typed conj method)
    (case method
      "Runtime.evaluate" {:result {:value "https://account.proton.me/login"}}
      "DOM.getDocument" {:root {:nodeId 1}}
      "DOM.querySelector" {:nodeId 7}
      {})))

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
                      :last-command "Input.insertText"}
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
