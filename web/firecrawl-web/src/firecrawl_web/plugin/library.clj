(ns firecrawl-web.plugin.library
  (:require [clojure.data.json :as json]
            [firecrawl-web.logic.cache :as cache]
            [firecrawl-web.logic.library :as library]
            [firecrawl-web.logic.report :as report]
            [firecrawl-web.logic.text :as text]
            [firecrawl-web.logic.usage :as usage]
            [firecrawl-web.plugin.api :as api]
            [firecrawl-web.plugin.secret :as secret]
            [firecrawl-web.plugin.spending :as spending]
            [firecrawl-web.plugin.store :as store]
            [firecrawl-web.plugin.web :as web]))

(defn- refuse-barred
  "Throw the refusal for a tool that may not run, or a library that is closed."
  [settings barrier details]
  (when barrier
    (throw (ex-info "This tool may not run here; see :alexandria in the configuration"
                    (merge {:reason barrier}
                           details
                           (when (= :tool-too-expensive barrier)
                             {:limit (get-in settings [:alexandria :max-credits-per-call])}))))))

(defn- tool-named
  "The provider and capability of a tool that is not closed to this user."
  [settings id]
  (refuse-barred settings (library/closed settings id) nil)
  (or (library/named id)
      (throw (ex-info "A tool is named provider/capability" {:reason :unknown-tool}))))

(defn- ask-for-free!
  "Ask the library something that costs nothing."
  [settings effects request]
  (api/call! settings effects (secret/api-key! settings) request))

(defn- contract!
  "The price and inputs of a tool, and why it may not run, if so."
  [settings effects id]
  (let [contract (library/contract id (ask-for-free! settings effects
                                                     (library/contract-request (tool-named settings id))))]
    (assoc contract :barrier (library/barrier settings contract))))

(defn- find!
  "List the tools that suit a question."
  [settings effects question limit]
  (refuse-barred settings (when (= :off (get-in settings [:alexandria :mode])) :library-off) nil)
  (let [answer
        (ask-for-free! settings effects (library/find-request (web/allowed-words settings question) (or limit 5)))
        tools (mapv #(assoc % :barrier (library/barrier settings %)) (library/offered answer))]
    {:tools tools :text (report/tools-text tools)}))

(defn- show!
  "Tell the price and inputs of a tool."
  [settings effects id]
  (let [contract (contract! settings effects id)]
    {:tool contract :text (report/contract-text contract)}))

(defn- outcome
  "The result of a tool with the text to show; saved tells about its copy."
  [settings id json-text saved]
  (let [data (json/read-str json-text)
        shown (text/as-json data)]
    (web/with-note (cond-> {:tool id
                            :result data
                            :text (report/tool-result-text
                                   {:id id :shown shown :file (:file saved)
                                    :inline-characters (get-in settings [:page :inline-characters])})
                            :tokens-full (usage/estimated-tokens shown)}
                     saved (assoc :saved saved)))))

(defn- run-allowed!
  "Run a tool whose present price is allowed, and keep its result."
  [{rules :cache :as settings} {:keys [now!] :as effects} call id options]
  (let [{:keys [price barrier]} (contract! settings effects id)]
    (refuse-barred settings barrier {:price price})
    (spending/paid! settings effects (assoc call :most-credits price)
                    (library/run-request (library/named id) options)
                    {:credits-used library/credits-used
                     :outcome-of (fn [answer]
                                   (let [found (text/as-indented-json (library/lean (library/result answer)))
                                         entry {:kind :tool :about id :bytes (count (.getBytes ^String found "UTF-8"))}
                                         file (store/save! rules (cache/tool-id id options) entry found (now!))]
                                     (outcome settings id found (when file {:file file}))))})))

(defn- run-tool!
  "Run a tool, or give the saved result of the same run."
  [settings effects via id options fresh]
  (let [{:keys [provider]} (tool-named settings id)
        _ (run! #(web/allowed-words settings %) (library/texts-in options))
        _ (run! #(web/allowed-address! settings effects %) (library/addresses-in options))
        call {:via via :command "library" :host provider}]
    (store/remembered! settings effects {:ids [(cache/tool-id id options)] :fresh fresh}
                       {:from-copy! (fn [{:keys [text file]} age-seconds instead-of]
                                      (web/booked-copy! settings effects call
                                                        (outcome settings id text {:file file :age-seconds age-seconds
                                                                                   :instead-of instead-of})))
                        :ask! #(run-allowed! settings effects call id options)})))

(defn library!
  "Find tools in the library, show one, or run one."
  [settings effects {{:keys [action about]} :subject {:keys [via limit options fresh]} :options}]
  (case action
    "find" (find! settings effects about limit)
    "show" (show! settings effects about)
    "run" (run-tool! settings effects via about (or options {}) fresh)))
