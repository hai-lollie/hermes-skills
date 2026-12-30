(ns firecrawl-web.plugin.cli
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [clojure.walk :as walk]
            [firecrawl-web.logic.balance :as balance]
            [firecrawl-web.logic.month :as month]
            [firecrawl-web.logic.report :as report]
            [firecrawl-web.logic.request :as request]
            [firecrawl-web.logic.settings :as settings]
            [firecrawl-web.logic.slots :as slots]
            [firecrawl-web.logic.text :as text]
            [firecrawl-web.logic.usage :as usage]
            [firecrawl-web.plugin.api :as api]
            [firecrawl-web.plugin.ledger :as ledger]
            [firecrawl-web.plugin.library :as library]
            [firecrawl-web.plugin.manuals :as manuals]
            [firecrawl-web.plugin.secret :as secret]
            [firecrawl-web.plugin.web :as web])
  (:import [java.io IOException]
           [java.net InetAddress UnknownHostException]
           [java.time Instant]))

(defn- settings-in!
  "The settings a file holds, refusing one that cannot be read as a map."
  [file]
  (let [found (try
                (edn/read-string (slurp (str file)))
                (catch IOException _ nil)
                (catch RuntimeException _ nil))]
    (when-not (map? found)
      (throw (ex-info "A settings file cannot be read; it must hold one map"
                      {:reason :unreadable-settings :file (str file)})))
    found))

(defn- hermes-home!
  "The home of Hermes, which HERMES_HOME may name."
  []
  (let [named (System/getenv "HERMES_HOME")]
    (if (str/blank? named)
      (str (System/getProperty "user.home") "/.hermes")
      named)))

(defn load-settings!
  "Load config.edn with config.local.edn laid over it and the home placeholder expanded."
  [config-file]
  (let [local-file (fs/path (fs/parent (fs/absolutize config-file)) "config.local.edn")
        home (hermes-home!)]
    (->> (when (fs/exists? local-file) (settings-in! local-file))
         (settings/merged (settings-in! config-file))
         (walk/postwalk #(if (string? %) (str/replace % "${HERMES_HOME}" home) %))
         settings/checked)))

(defn- addresses-of!
  "The IP addresses a host name leads to; none when this machine does not know it."
  [host]
  (try
    (vec (InetAddress/getAllByName host))
    (catch UnknownHostException _ [])))

(defn- credits!
  "Tell the balance, what is left of the monthly limit and how many pages fit at once."
  [{{:keys [max-credits-per-month] :as budget} :budget :keys [concurrency] :as settings} {:keys [now!] :as effects} _]
  (let [api-key (secret/api-key! settings)
        {:keys [remaining] :as known} (balance/balance (api/call! settings effects api-key balance/request))
        {:keys [most active]} (slots/parallel (api/call! settings effects api-key slots/request))
        used (ledger/month-total! budget (now!))
        _ (ledger/remember-balance! budget remaining (now!))
        _ (when most (ledger/remember-parallel! budget most (now!)))
        credits (merge known {:monthly-limit max-credits-per-month
                              :used-this-month used
                              :left-this-month (some-> max-credits-per-month (- used))
                              :parallel {:account most :skill (slots/usable concurrency most) :active active}})]
    (assoc credits :text (report/credits-text credits))))

(defn- usage!
  "Report the calls of a month, this one unless another is named."
  [{{:keys [timezone] :as budget} :budget {:keys [inline-characters]} :page} {:keys [now!]}
   {{asked-month :month grouping :by} :options}]
  (let [at (if asked-month (month/starting timezone asked-month) (now!))
        calls (ledger/calls-of-month! budget at)
        monthly (assoc (usage/report {:time-zone timezone :by (or grouping :command)
                                      :most-tokens-shown (quot inline-characters 4)}
                                     calls)
                       :month (month/named timezone at))]
    (assoc monthly :text (report/usage-text monthly))))

(defn command!
  "Run one command line and return its outcome, with the text to show under :text."
  [settings effects command-line]
  (let [{:keys [command] :as asked} (request/command-request command-line)]
    (case command
      :help {:text request/usage}
      :search (web/search! settings effects asked)
      :read (web/read! settings effects asked)
      :ask (web/ask! settings effects asked)
      :library (library/library! settings effects asked)
      :manual (manuals/manual! settings effects asked)
      :cache (web/cache! settings effects asked)
      :credits (credits! settings effects asked)
      :usage (usage! settings effects asked))))

(defn- printed
  "Data in the format asked for: JSON, or else EDN."
  [data-format data]
  (if (= :json data-format)
    (text/as-json data)
    (pr-str data)))

(defn main!
  "Run the command line beside a config file, print the outcome and exit."
  [beside-file command-line]
  (let [data-format (request/format-asked command-line)]
    (try
      (let [settings (load-settings! (fs/path (fs/parent (fs/absolutize beside-file)) "config.edn"))
            effects {:now! #(Instant/now) :sleep! #(Thread/sleep (long %)) :addresses-of! addresses-of!}
            outcome (dissoc (command! settings effects command-line) :tokens-full)]
        (println (case data-format
                   :json (printed :json outcome)
                   :edn (printed :edn (dissoc outcome :text))
                   (:text outcome))))
      (catch clojure.lang.ExceptionInfo refusal
        (let [{:keys [reason] :as details} (ex-data refusal)]
          (binding [*out* *err*]
            (println (printed data-format (merge {:refused reason :explanation (ex-message refusal)}
                                                 (dissoc details :reason)))))
          (System/exit 1))))))
