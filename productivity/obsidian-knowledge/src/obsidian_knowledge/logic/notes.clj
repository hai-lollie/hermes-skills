(ns obsidian-knowledge.logic.notes
  (:require [clojure.string :as str]))

(def ^:private frontmatter-pattern #"(?s)\A---\n(.*?)\n---\n(.*)\z")
(def ^:private wiki-link-pattern #"\[\[([^\]]+)\]\]")

(defn- property-value [raw-value]
  (let [trimmed (str/trim raw-value)]
    (cond
      (and (str/starts-with? trimmed "[") (str/ends-with? trimmed "]"))
      (mapv property-value
            (remove str/blank? (str/split (subs trimmed 1 (dec (count trimmed))) #",")))

      (and (<= 2 (count trimmed))
           (str/starts-with? trimmed "\"")
           (str/ends-with? trimmed "\""))
      (subs trimmed 1 (dec (count trimmed)))

      :else trimmed)))

(defn- frontmatter [properties]
  (into {}
        (keep (fn [line]
                (when-let [[_ property raw-value] (re-matches #"([A-Za-z0-9_-]+):\s*(.*)" line)]
                  [(keyword property) (property-value raw-value)])))
        (str/split-lines properties)))

(defn- note-title [relative-path body]
  (or (second (re-find #"(?m)^#\s+(.+)$" body))
      (-> relative-path (str/split #"/") last (str/replace #"\.md$" ""))))

(defn- note-summary [body]
  (->> (str/split body #"\n\s*\n")
       (map str/trim)
       (remove #(or (str/blank? %) (str/starts-with? % "#")))
       first))

(defn- note-links [body]
  (mapv (fn [[_ target]]
          (-> target (str/split #"[|#]") first str/trim))
        (re-seq wiki-link-pattern body)))

(defn note-from-markdown [relative-path markdown]
  (let [normalized-markdown (str/replace markdown "\r\n" "\n")
        [_ raw-properties body] (or (re-matches frontmatter-pattern normalized-markdown) [nil "" normalized-markdown])
        properties (frontmatter raw-properties)
        clean-body (str/trim body)]
    {:path relative-path
     :id (:id properties)
     :title (note-title relative-path clean-body)
     :type (:type properties)
     :status (:status properties)
     :confidence (:confidence properties)
     :updated (:updated properties)
     :tags (:tags properties)
     :links (note-links clean-body)
     :summary (note-summary clean-body)
     :body clean-body}))

(defn search-notes [catalog {:keys [query limit tag] :as options :or {limit 10}}]
  (let [note-type (:type options)
        eligible-notes (cond->> catalog
                         note-type (filter #(= note-type (:type %)))
                         tag (filter #(some #{tag} (:tags %))))
        needle (str/lower-case (str/trim (str query)))
        terms (re-seq #"[\p{L}\p{N}]+" needle)
        score-note (fn [note]
                     (let [title (str/lower-case (or (:title note) ""))
                           body (str/lower-case (or (:body note) ""))
                           identifier (str/lower-case (or (:id note) ""))
                           tags (str/lower-case (str/join " " (:tags note)))
                           phrase-score (+ (if (= identifier needle) 1000 0)
                                           (if (= title needle) 500 0)
                                           (if (str/includes? title needle) 150 0)
                                           (if (str/includes? body needle) 40 0))
                           term-score (reduce +
                                              (map (fn [term]
                                                     (+ (if (str/includes? title term) 30 0)
                                                        (if (str/includes? tags term) 20 0)
                                                        (if (str/includes? body term) 5 0)))
                                                   terms))]
                       (+ phrase-score term-score)))
        matches (->> eligible-notes
                     (keep (fn [note]
                             (let [score (score-note note)]
                               (when (and (seq needle) (pos? score))
                                 (assoc (select-keys note
                                                     [:path :id :title :type :status :confidence
                                                      :updated :tags :summary])
                                        :score score
                                        :snippet (or (:summary note) (:body note)))))))
                     (sort-by (juxt (comp - :score) :title :path))
                     vec)]
    {:query query
     :total (count matches)
     :matches (vec (take limit matches))}))

(defn related-notes [catalog note-path]
  (let [anchor (first (filter #(= note-path (:path %)) catalog))
        _ (when-not anchor (throw (ex-info "Note is absent from the index" {:path note-path})))
        identities (fn [note]
                     (let [path (:path note)
                           filename (some-> path (str/split #"/") last)]
                       (set (remove nil? [path (:title note) (:id note)
                                          (some-> path (str/replace #"\.md$" ""))
                                          filename
                                          (some-> filename (str/replace #"\.md$" ""))]))))
        anchor-identities (identities anchor)
        resolve-link (fn [target]
                       (filter #(contains? (identities %) target) catalog))
        summary #(select-keys % [:path :id :title :type])
        outgoing (->> (:links anchor) (mapcat resolve-link) distinct (sort-by :path))
        incoming (->> catalog
                      (remove #(= note-path (:path %)))
                      (filter #(some anchor-identities (:links %)))
                      (sort-by :path))]
    {:path note-path
     :title (:title anchor)
     :outgoing (mapv summary outgoing)
     :incoming (mapv summary incoming)}))
