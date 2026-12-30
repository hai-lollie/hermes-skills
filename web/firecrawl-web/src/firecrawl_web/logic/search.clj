(ns firecrawl-web.logic.search
  (:require [clojure.string :as str]
            [firecrawl-web.logic.site :as site]
            [firecrawl-web.logic.text :as text]))

(defn request
  "What to ask the provider for a search that returns only passages about the question."
  [{:keys [query limit country max-characters since until sites categories source with-tools]}]
  {:method :post
   :path "/search"
   :body (cond-> {:query query
                  :limit limit
                  :country country
                  :highlights {:maxCharacters max-characters}}
           since (assoc-in [:date :from] since)
           until (assoc-in [:date :to] until)
           (seq sites) (assoc :includeDomains sites)
           (seq categories) (assoc :categories categories)
           (= "papers" source) (assoc :sources ["papers"])
           (and with-tools (not= "papers" source)) (assoc :sources ["web" "alexandria"]
                                                          :toolDetail "summary"
                                                          :domainTools false))})

(def ^:private site-operator
  "A site named among the words of a search, such as site:docs.example.org."
  #"(?i)(?<!\S)site:([a-z0-9.-]+)(?!\S)")

(defn narrowed
  "A search whose words name one site, limited to that site; any other as it is."
  [{:keys [query sites source] :as asked}]
  (let [[[_ named] & others] (re-seq site-operator query)
        words (str/trim (str/replace (str/replace query site-operator "") #"\s+" " "))]
    (if (and named (site/site-name? named) (empty? others) (empty? sites) (not= "papers" source)
             (not (str/blank? words)))
      (assoc asked :query words :sites [(text/lower named)])
      asked)))

(defn most-credits
  "The highest cost of a search: two credits for every ten results asked for."
  [{:keys [limit]}]
  (* 2 (quot (+ limit 9) 10)))

(defn credits-used
  "The credits the provider says a search used; nil when it does not say."
  [{:keys [creditsUsed]}]
  (when (nat-int? creditsUsed)
    creditsUsed))

(defn- tidy
  "Text without repeated spaces and empty lines."
  [text]
  (-> (str text)
      (str/replace #"[^\S\n]+" " ")
      (str/replace #"\s*\n\s*" "\n")
      str/trim))

(defn from-passages
  "Passages of a saved manual in the shape of search results."
  [about passages most-results most-characters]
  (into []
        (comp (take most-results)
              (map (fn [{:keys [source heading text]}]
                     {:title (str/replace (str heading) #"^#+\s+" "")
                      :url (or source about)
                      :passage (text/shortened (tidy text) most-characters)})))
        passages))

(defn findings
  "The results of a search as title, address and a passage of at most limit characters."
  [answer limit]
  (into []
        (comp (remove #(str/blank? (:url %)))
              (map (fn [{:keys [title url description]}]
                     {:title (tidy title) :url url :passage (text/shortened (tidy description) limit)})))
        (get-in answer [:data :web])))

(defn- paper-address
  "Where a paper can be read, by the first of its public numbers that has a page."
  [{:keys [doi arxiv pmcid pmid]}]
  (some (fn [[[number] page]] (when number (format page number)))
        [[doi "https://doi.org/%s"]
         [arxiv "https://arxiv.org/abs/%s"]
         [pmcid "https://pmc.ncbi.nlm.nih.gov/articles/%s/"]
         [pmid "https://pubmed.ncbi.nlm.nih.gov/%s/"]]))

(defn papers
  "The papers of a search as title, address and the start of the abstract."
  [answer limit]
  (mapv (fn [{:keys [title abstract ids]}]
          {:title (tidy title) :url (paper-address ids) :passage (text/shortened (tidy abstract) limit)})
        (get-in answer [:data :papers])))
