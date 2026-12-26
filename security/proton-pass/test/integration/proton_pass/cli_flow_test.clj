(ns proton-pass.cli-flow-test
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [proton-pass.loopback :as loopback]
            [proton-pass.plugin.cli :as cli]
            [proton-pass.workspace :as workspace]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]]))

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
      "Page.getFrameTree" {:frameTree {:frame {:id "main-frame" :url "https://account.proton.me/login"
                                               :securityOrigin "https://account.proton.me"}}}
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

(defn- card-answer
  "Answer like an active pass-cli session holding the synthetic card item, recording each request."
  [calls]
  (fn [{[command] :arguments :as request}]
    (swap! calls conj request)
    (case command
      "info" {:exit 0 :out (fixture "info.json") :err ""}
      "item" {:exit 0 :out (fixture "card-view.json") :err ""})))

(def ^:private checkout-targets
  [{:id "PAGE-1" :type "page" :url "https://shop.example/checkout"}
   {:id "PAGE-2" :type "page" :url "https://other.example/checkout"}
   {:id "FRAME-1" :type "iframe" :url "https://fields.example/secure" :parentId "PAGE-1"}
   {:id "FRAME-2" :type "iframe" :url "https://fields.example/secure" :parentId "PAGE-2"}])

(defn- parent-origin
  "The origin of the listed page that embeds a frame."
  [{:keys [parentId]}]
  (some (fn [{:keys [id url]}] (when (= parentId id) (str/replace url #"^(https://[^/]+).*$" "$1")))
        checkout-targets))

(defn- fake-card-frame
  "Build a fake DevTools card field frame inside a page on parent-origin that records insertions."
  [inserted parent-origin]
  (fn [method params]
    (case method
      "Page.getFrameTree" {:frameTree {:frame {:id "card-frame" :url "https://fields.example/secure"
                                               :securityOrigin "https://fields.example"}}}
      "Page.createIsolatedWorld" {:executionContextId 100}
      "Runtime.evaluate" {:result {:objectId "document-0"}}
      "DOM.getDocument" {:root {:nodeId 1}}
      "DOM.querySelector" {:nodeId 7}
      "Runtime.callFunctionOn" (if (empty? (:arguments params))
                                 {:result (if (:returnByValue params) {:value [parent-origin]} {:objectId "ancestors"})}
                                 (let [[_origins _parents selector secret] (map :value (:arguments params))]
                                   (swap! inserted conj [selector secret])
                                   {:result {:value {:status "filled"}}})))))

(defn- card-code-run!
  "Run fill-card-code through main! over the fake checkout; report what was printed, chosen and read."
  [page-origin]
  (let [calls (atom [])
        chosen (atom nil)
        inserted (atom [])
        printed (with-out-str
                  (cli/main! {:command :fill-card-code :settings settings
                              :vault "Agent Vault" :item "Example Card" :card-ending "1111"
                              :page-origin page-origin :field-origin "https://fields.example"
                              :selector "#securityCode" :purpose "Pay for the order"
                              :effects {:run-command! (card-answer calls)
                                        :with-target! (fn [choose-target work]
                                                        (let [frame (choose-target checkout-targets)]
                                                          (reset! chosen (:id frame))
                                                          (work (fake-card-frame inserted (parent-origin frame)))))}}))]
    {:printed printed :chosen @chosen :inserted @inserted
     :reasons (keep #(get-in % [:environment "PROTON_PASS_AGENT_REASON"]) @calls)}))

(defflow fill-card-code-fills-the-checkout-card-field-and-prints-only-the-ending-flow
  (flow/flow "given a card item, when the code is filled from the command line, then only the ending is printed"
             [run (flow/invoke #(card-code-run! "https://shop.example"))]
             (match? {:printed "{:filled :card-code, :card-ending \"1111\"}\n"
                      :chosen "FRAME-1"
                      :inserted [["#securityCode" "123"]]
                      :reasons ["Fill the card security code: Pay for the order"]
                      :code-printed? false}
                     (assoc run :code-printed? (boolean (re-find #"123|4111" (:printed run)))))))

(defflow fill-card-code-takes-one-or-several-checkout-origins-flow
  (flow/flow "a list of checkout origins is honoured as a whole, so a frame on any listed origin counts"
             [runs (flow/invoke #(hash-map :other-only (card-code-run! ["https://other.example"])
                                           :both (try (card-code-run! ["https://shop.example" "https://other.example"])
                                                      (catch clojure.lang.ExceptionInfo e (ex-data e)))))]
             (match? {:other-only {:chosen "FRAME-2"}
                      :both {:reason :card-field-not-found :found 2}}
                     runs)))

(defflow fill-card-code-without-a-field-origin-touches-nothing-flow
  (flow/flow "a command line without a field origin is refused before the browser or the vault is reached"
             [calls (flow/invoke #(atom []))
              listed (flow/invoke #(atom false))
              refusal (flow/invoke #(try (cli/main! {:command :fill-card-code :settings settings
                                                     :vault "Agent Vault" :item "Example Card" :card-ending "1111"
                                                     :page-origin "https://shop.example"
                                                     :selector "#securityCode" :purpose "Pay for the order"
                                                     :effects {:run-command! (card-answer calls)
                                                               :with-target! (fn [_choose-target _work]
                                                                               (reset! listed true))}})
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
             (match? {:refusal {:reason :invalid-origin :field :field-origin} :calls [] :listed? false}
                     {:refusal refusal :calls @calls :listed? @listed})))

(defn- configured-browser!
  "Serve a DevTools listing whose only card field frame sits in a page of an unexpected origin."
  []
  (let [requested (atom [])
        server (loopback/answering-server!
                (fn [_port path]
                  (swap! requested conj path)
                  (json/write-str [{:id "PAGE-1" :type "page" :url "https://shop.example.invalid/"}
                                   {:id "FRAME-1" :type "iframe" :url "https://fields.example/"
                                    :parentId "PAGE-1"}])))]
    {:server server :requested requested :endpoint (str "http://127.0.0.1:" (:port server))}))

(defflow fill-card-code-looks-in-the-configured-devtools-endpoint-flow
  {:init configured-browser! :cleanup #((:stop! (:server %)))}
  (flow/flow "with a configured endpoint, the card field is looked for in that browser before any vault read"
             [{:keys [endpoint requested]} (flow/get-state identity)
              refusal (flow/invoke #(try (cli/main! {:command :fill-card-code
                                                     :settings (assoc settings :devtools-endpoint endpoint)
                                                     :vault "Agent Vault" :item "Example Card" :card-ending "1111"
                                                     :page-origin "https://shop.example"
                                                     :field-origin "https://fields.example"
                                                     :selector "#securityCode" :purpose "Pay for the order"})
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
             (match? {:refusal {:reason :card-field-not-found :found 0} :listed? true}
                     {:refusal refusal :listed? (boolean (some #{"/json/list"} @requested))})))

(defflow local-config-deep-merges-and-expands-hermes-home-flow
  {:init (fn []
           (let [workspace (workspace/workspace!)]
             (spit (str workspace "/config.edn")
                   (pr-str {:command "pass-cli" :session-dir "${HERMES_HOME}/pass-cli-session"
                            :timeout-ms 30000 :reason-max-length 300}))
             (spit (str workspace "/config.local.edn") (pr-str {:timeout-ms 5000}))
             {:workspace workspace :config-path (str workspace "/config.edn")}))
   :cleanup workspace/delete-workspace!}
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
