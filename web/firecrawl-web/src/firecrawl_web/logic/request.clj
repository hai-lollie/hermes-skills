(ns firecrawl-web.logic.request
  (:require [babashka.cli :as cli]
            [clojure.data.json :as json]
            [clojure.string :as str]
            [firecrawl-web.logic.site :as site]
            [firecrawl-web.logic.text :as text])
  (:import [java.time DateTimeException LocalDate YearMonth]))

(def usage
  "What the command line accepts."
  (str/join
   "\n"
   ["Usage: bb web <command> [options]"
    ""
    "Commands:"
    "  search WORDS   Search the web and return short passages."
    "                 --limit 1-100 --country CC --since YYYY-MM-DD --until YYYY-MM-DD"
    "                 --site HOST (repeatable) --category developer|gov|research|pdf (repeatable) --fresh"
    "                 --source papers (research papers; not with --site or --category)"
    "  read URL       Read one page as text."
    "                 --country CC --links --fresh --max-pages 1-1000"
    "                 --costly (allow a site that has its own, higher price)"
    "  ask URL        Return only the passages of a page or saved manual that answer a question."
    "                 --about QUESTION --max-chars 100-20000 --country CC --fresh --costly"
    "                 --remote (the provider picks the passages, for five credits)"
    "  manual URL     Save every page below an address, to ask it for free later."
    "                 --max-pages 1-1000 (how many credits it may cost) --country CC --fresh"
    "  library find WORDS   List data tools with their prices: --limit 1-100"
    "  library show TOOL    Show the inputs and price of a tool, named provider/capability."
    "  library run TOOL     Run a tool, if its price is allowed: --options JSON --fresh"
    "  cache list     List the saved copies: --site HOST (repeatable)"
    "  cache clear    Delete the saved copies: --site HOST (repeatable)"
    "  credits        Show the balance and what is left of the monthly limit."
    "  usage          Report the calls of a month: --month YYYY-MM --by command|day|site|country"
    "  help           Show this text."
    ""
    "A saved copy is used while it is fresh; --fresh asks the provider anew."
    "Every command takes --edn or --json, to print data instead of text."]))

(defn- one-of?
  "A check that a number lies between two others."
  [least most]
  #(<= least % most))

(defn- readable-date?
  "Tell whether a text is a calendar date such as 2026-03-15."
  [text]
  (try
    (boolean (LocalDate/parse text))
    (catch DateTimeException _ false)))

(defn- readable-month?
  "Tell whether a text is a month such as 2026-03."
  [text]
  (try
    (boolean (YearMonth/parse text))
    (catch DateTimeException _ false)))

(defn- json-object
  "The JSON object a text holds; nil when it holds none."
  [text]
  (try
    (let [value (json/read-str text)]
      (when (map? value)
        value))
    (catch Exception _ nil)))

(def ^:private option-rules
  "How each option is read and what makes its value usable."
  {:edn [:boolean boolean?]
   :json [:boolean boolean?]
   :via [:string #{"terminal" "web_search" "web_extract" "web_ask"}]
   :limit [:long (one-of? 1 100)]
   :country [text/upper #(re-matches #"[A-Z]{2}" %)]
   :since [:string readable-date?]
   :until [:string readable-date?]
   :site [[:string] #(every? site/site-name? %)]
   :category [[:string] #(every? #{"developer" "gov" "research" "pdf"} %)]
   :source [:string #{"web" "papers"}]
   :options [json-object map?]
   :links [:boolean boolean?]
   :fresh [:boolean boolean?]
   :costly [:boolean boolean?]
   :max-pages [:long (one-of? 1 1000)]
   :about [:string string?]
   :max-chars [:long (one-of? 100 20000)]
   :remote [:boolean boolean?]
   :month [:string readable-month?]
   :by [:keyword #{:command :day :site :country}]})

(def ^:private commands
  "Per command: the options it takes and what it is about, if anything."
  {:search {:options [:limit :country :since :until :site :category :source :fresh] :subject :words}
   :library {:options [:limit :options :fresh] :subject :library-action}
   :read {:options [:country :links :fresh :max-pages :costly] :subject :address}
   :ask {:options [:about :max-chars :country :remote :fresh :costly] :subject :address}
   :manual {:options [:max-pages :country :fresh] :subject :address}
   :credits {:options []}
   :cache {:options [:site] :subject :action}
   :usage {:options [:month :by]}})

(defn- refuse
  "Throw the refusal for a command line that asks for something else."
  [refusal]
  (throw (ex-info "The command line is not one this tool accepts; run it with help for the usage" refusal)))

(defn- options-and-words
  "Read a command's words into options and loose words, refusing what it does not take."
  [accepted words]
  (let [[leading-words others] (split-with #(not (str/starts-with? % "-")) words)]
    (try
      (-> (cli/parse-args others {:coerce (update-vals (select-keys option-rules accepted) first)
                                  :restrict accepted})
          (update :args #(concat leading-words %)))
      (catch clojure.lang.ExceptionInfo problem
        (refuse {:reason :invalid-option :option (:option (ex-data problem))})))))

(defn- subject-of
  "What a command is about: the words of a search, one address, or nothing."
  [kind loose-words]
  (let [text (str/trim (str/join " " loose-words))]
    (when (< (case kind :words (count loose-words) (:address :action) 1 0) (count loose-words))
      (refuse {:reason :unexpected-argument}))
    (when (and kind (str/blank? text))
      (refuse {:reason :missing-subject}))
    (when (and (= :action kind) (not (#{"list" "clear"} text)))
      (refuse {:reason :unexpected-argument}))
    (when kind
      text)))

(defn- library-subject
  "What to do in the library, and with which tool or question."
  [[action & about :as loose-words]]
  (let [text (str/trim (str/join " " about))]
    (cond
      (empty? loose-words) (refuse {:reason :missing-subject})
      (not (#{"find" "show" "run"} action)) (refuse {:reason :unexpected-argument})
      (str/blank? text) (refuse {:reason :missing-subject})
      (and (not= "find" action) (next about)) (refuse {:reason :unexpected-argument})
      :else {:action action :about text})))

(defn command-request
  "Read a command line into the command it names, its subject and its options."
  [command-line]
  (let [[word & words] command-line
        command (keyword (str word))
        {:keys [options subject] :as known} (commands command)]
    (cond
      (contains? #{nil "help" "--help"} word) {:command :help}
      (nil? known) (refuse {:reason :unknown-command})
      :else (let [{:keys [opts args]} (options-and-words (into [:edn :json :via] options) words)]
              (doseq [[option value] opts]
                (when-not ((second (option-rules option)) value)
                  (refuse {:reason :invalid-option :option option})))
              (when (and (= "papers" (:source opts)) (or (:site opts) (:category opts)))
                (refuse {:reason :invalid-option :option :source}))
              (when (and (= :ask command) (str/blank? (:about opts)))
                (refuse {:reason :missing-question}))
              {:command command
               :subject (if (= :library-action subject) (library-subject args) (subject-of subject args))
               :options (merge {:via "terminal"} opts)}))))

(defn format-asked
  "The data format a command line asks for, :json or :edn; nil for text."
  [command-line]
  (let [options (take-while #(not= "--" %) command-line)
        asked? (fn [switched-on] (some #(re-matches switched-on %) options))]
    (cond
      (asked? #"--json(?:=(?i:true))?") :json
      (asked? #"--edn(?:=(?i:true))?") :edn)))
