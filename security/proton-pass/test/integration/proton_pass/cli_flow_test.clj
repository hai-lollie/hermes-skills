(ns proton-pass.cli-flow-test
  (:require [clojure.data.json :as json]
            [clojure.edn :as edn]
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

(def ^:private remote-fills
  {:fill {:item "Example Login" :step :password :selector "#password" :page-origin "https://account.proton.me"}
   :fill-card-code {:item "Example Card" :card-ending "1111" :page-origin "https://shop.example"
                    :field-origin "https://fields.example" :selector "#securityCode"}})

(defn- remote-browser-run!
  "Run a fill naming a remote browser file through main!; report the refusal and whether its address was dialled."
  [{:keys [workspace endpoint]} command hosts]
  (let [listener (loopback/dial-counting-server!)]
    (try
      (let [address-file (workspace/file! workspace (name command) "rw-------"
                                          (str "wss://127.0.0.1:" (:port listener) "/cdp?token=synthetic-token"))
            refusal (try
                      (cli/main! (merge {:command command
                                         :settings (assoc settings :command "/nonexistent/pass-cli"
                                                          :devtools-endpoint endpoint
                                                          :remote-browser {:hosts hosts})
                                         :vault "Agent Vault" :purpose "Remote browser flow"
                                         :remote-browser address-file}
                                        (remote-fills command)))
                      (catch clojure.lang.ExceptionInfo e (ex-data e)))]
        {:refusal refusal :dialled (pos? @(:dials listener))})
      (finally
        ((:stop! listener))))))

(defn- remote-browser-runs!
  "Run both fills against a remote browser under one list of allowed hosts."
  [state hosts]
  {:fill (remote-browser-run! state :fill hosts)
   :fill-card-code (remote-browser-run! state :fill-card-code hosts)})

(defn- devtools-requests
  "The DevTools paths the local listing was asked for; other programs probing its port are left out."
  [{:keys [requested]}]
  (filterv #(str/starts-with? % "/json") @requested))

(defn- local-browser-and-workspace!
  "Serve a local DevTools listing that notes every request, beside a workspace for address files."
  []
  (assoc (configured-browser!) :workspace (workspace/workspace!)))

(defn- stop-local-browser-and-workspace!
  "Stop the local listing and delete the workspace."
  [{:keys [server] :as state}]
  ((:stop! server))
  (workspace/delete-workspace! state))

(defflow fills-naming-a-remote-browser-on-a-listed-host-dial-only-its-address-flow
  {:init local-browser-and-workspace! :cleanup stop-local-browser-and-workspace!}
  (flow/flow "with the host listed, both fills dial the remote address before any vault read, never the local browser"
             [state (flow/get-state identity)
              runs (flow/invoke #(remote-browser-runs! state ["browsers.example" "127.0.0.1"]))]
             (match? {:runs {:fill {:refusal {:reason :browser-unreachable} :dialled true}
                             :fill-card-code {:refusal {:reason :browser-unreachable} :dialled true}}
                      :listed-locally []}
                     {:runs runs :listed-locally (devtools-requests state)})))

(defflow fills-naming-a-remote-browser-on-an-unlisted-host-reach-nothing-flow
  {:init local-browser-and-workspace! :cleanup stop-local-browser-and-workspace!}
  (flow/flow "without the host listed, both fills are refused before any connection, vault read or local browser"
             [state (flow/get-state identity)
              runs (flow/invoke #(hash-map :another-host-listed (remote-browser-runs! state ["browsers.example"])
                                           :no-host-listed (remote-browser-runs! state nil)))
              :let [refused {:refusal {:reason :remote-browser-not-allowed :host "127.0.0.1"} :dialled false}]]
             (match? {:runs {:another-host-listed {:fill refused :fill-card-code refused}
                             :no-host-listed {:fill refused :fill-card-code refused}}
                      :listed-locally []}
                     {:runs runs :listed-locally (devtools-requests state)})))

(defn- malformed-remote-run!
  "Run a fill whose :remote-browser is present but names no file, beside a configured local browser."
  [{:keys [endpoint]} command remote-browser]
  (try
    (cli/main! (merge {:command command
                       :settings (assoc settings :command "/nonexistent/pass-cli"
                                        :devtools-endpoint endpoint
                                        :remote-browser {:hosts ["127.0.0.1"]})
                       :vault "Agent Vault" :purpose "Remote browser flow"
                       :remote-browser remote-browser}
                      (remote-fills command)))
    (catch clojure.lang.ExceptionInfo e (:reason (ex-data e)))))

(defflow a-remote-browser-option-that-names-no-file-never-selects-the-local-browser-flow
  {:init local-browser-and-workspace! :cleanup stop-local-browser-and-workspace!}
  (flow/flow "a present :remote-browser of any value but a path is refused, and the local browser is never asked"
             [state (flow/get-state identity)
              refusals (flow/invoke
                        #(into {} (for [command [:fill :fill-card-code]
                                        remote-browser [nil false true 42 "" {} [] :address 'address]]
                                    [[command remote-browser] (malformed-remote-run! state command remote-browser)])))]
             (match? {:refusals (zipmap (keys refusals) (repeat :remote-browser-file-unreadable))
                      :commands-run 18
                      :listed-locally []}
                     {:refusals refusals :commands-run (count refusals) :listed-locally (devtools-requests state)})))

(defflow a-fresh-install-allows-no-remote-browser-flow
  {:init local-browser-and-workspace! :cleanup stop-local-browser-and-workspace!}
  (flow/flow "with the public configuration alone, no host is listed and a remote browser is refused"
             [state (flow/get-state identity)
              :let [public-hosts (get-in (edn/read-string (slurp "config.edn")) [:remote-browser :hosts])]
              run (flow/invoke #(remote-browser-run! state :fill public-hosts))]
             (match? {:public-hosts []
                      :run {:refusal {:reason :remote-browser-not-allowed :host "127.0.0.1"} :dialled false}}
                     {:public-hosts public-hosts :run run})))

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
