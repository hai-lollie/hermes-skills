(ns firecrawl-web.logic.library
  (:require [clojure.string :as str]
            [clojure.walk :as walk]
            [firecrawl-web.logic.text :as text]))

(defn named
  "The provider and capability a tool is named by; nil when a text names no tool."
  [id]
  (when-let [[_ provider capability] (re-matches #"(\w[\w.-]*)/(\w[\w.-]*(?:/\w[\w.-]*)*)" (str id))]
    {:provider provider :capability capability}))

(defn- denied?
  "Tell whether a tool is denied by itself, its provider, its kind (*/kind) or its shop."
  [{:keys [excluded-sites] {:keys [deny]} :alexandria} id]
  (let [any-provider (str/replace-first id #"^[^/]+" "*")
        shops (map #(str/replace (text/lower %) "." "-") excluded-sites)]
    (boolean (some (fn [entry]
                     (some #(str/starts-with? (str % "/") (str entry "/")) [id any-provider]))
                   (concat deny shops)))))

(defn closed
  "Why a tool may not run whatever its price, or nil."
  [{{:keys [mode]} :alexandria :as settings} id]
  (cond
    (= :off mode) :library-off
    (denied? settings id) :tool-denied))

(defn barrier
  "Why a tool may not run, or nil when it may."
  [{{:keys [mode max-credits-per-call]} :alexandria :as settings} {:keys [id price per-record]}]
  (or (closed settings id)
      (cond
        (or (nil? price) per-record) :tool-price-unknown
        (zero? price) nil
        (= :free mode) :tool-not-free
        (< max-credits-per-call price) :tool-too-expensive)))

(defn- tool
  "What matters about a tool the provider describes."
  [{:keys [id description creditsCost perRecord]}]
  {:id id
   :price (when (nat-int? creditsCost) creditsCost)
   :per-record (boolean perRecord)
   :description (str/trim (str/replace (str description) #"\s+" " "))})

(defn offered
  "The tools that came with a search."
  [answer]
  (into [] (comp (filter (comp named :id)) (map tool)) (get-in answer [:data :tools])))

(defn suggestions
  "The first of some tools that may run."
  [{{:keys [max-suggestions]} :alexandria :as settings} tools]
  (into [] (comp (remove #(barrier settings %)) (take max-suggestions)) tools))

(defn find-request
  "What to ask the provider for tools that suit a question."
  [question limit]
  {:method :post
   :path "/search"
   :body {:query question :sources ["alexandria"] :limit limit :toolDetail "summary"}})

(defn run-request
  "What to ask the provider for running a tool."
  [{:keys [provider capability]} options]
  {:method :post
   :path "/scrape"
   :body {:alexandria {:provider provider :capability capability :options options}}})

(defn texts-in
  "Every text among the inputs of a tool, at any depth."
  [options]
  (filterv string? (tree-seq coll? seq options)))

(defn addresses-in
  "The inputs of a tool that are web addresses as a whole, at any depth."
  [options]
  (into [] (comp (map str/trim) (filter #(re-find #"(?i)^https?:" %))) (texts-in options)))

(defn contract-request
  "What to ask the provider for the price and inputs of a tool."
  [{:keys [provider capability]}]
  (run-request {:provider "firecrawl" :capability "find-tools"}
               {:providers [provider] :capabilities [capability] :level "tools" :expand ["options"]}))

(defn contract
  "The price and inputs of a tool, refusing one the library does not have."
  [id answer]
  (if-let [found (first (filter #(= id (:id %)) (get-in answer [:data :alexandria 0 :data :items])))]
    (assoc (tool found) :options (vec (:options found)))
    (throw (ex-info "The library has no such tool; look for one with library find" {:reason :unknown-tool}))))

(defn result
  "The data a tool returned, refusing an error."
  [answer]
  (let [{:keys [data error]} (get-in answer [:data :alexandria 0])]
    (when error
      (throw (ex-info "The tool did not run; library show tells its inputs"
                      {:reason :tool-error :code (:code error) :message (:message error)})))
    (when (nil? data)
      (throw (ex-info "The tool returned no data" {:reason :unexpected-answer})))
    data))

(defn credits-used
  "The credits the provider says a run cost; nil when it does not say."
  [answer]
  (let [credits (get-in answer [:data :creditsCost])]
    (when (nat-int? credits)
      credits)))

(defn- empty-part?
  "Tell whether a value says nothing."
  [value]
  (or (nil? value) (and (or (coll? value) (string? value)) (empty? value))))

(defn lean
  "Data without the parts that say nothing."
  [data]
  (walk/postwalk (fn [value]
                   (cond
                     (map-entry? value) value
                     (map? value) (into {} (remove (comp empty-part? val)) value)
                     (sequential? value) (into [] (remove empty-part?) value)
                     :else value))
                 data))
