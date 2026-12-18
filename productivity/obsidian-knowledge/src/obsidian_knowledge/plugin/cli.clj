(ns obsidian-knowledge.plugin.cli
  (:require [clojure.java.io :as io]
            [obsidian-knowledge.logic.notes :as notes]
            [obsidian-knowledge.plugin.config :as config]
            [obsidian-knowledge.plugin.index :as index])
  (:import [java.nio.file Files LinkOption Paths]))

(defn read-note! [vault-path relative-path]
  (let [canonical-vault (.toRealPath vault-path (make-array LinkOption 0))
        note-path (.normalize (.resolve canonical-vault relative-path))]
    (when-not (.startsWith note-path canonical-vault)
      (throw (ex-info "Note path escapes the vault" {:path relative-path})))
    (when-not (Files/isRegularFile note-path (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))
      (throw (ex-info "Note does not exist" {:path relative-path})))
    (when-not (.startsWith (.toRealPath note-path (make-array LinkOption 0)) canonical-vault)
      (throw (ex-info "Note path escapes the vault" {:path relative-path})))
    (notes/note-from-markdown relative-path (slurp (.toFile note-path)))))

(def ^:private default-boundaries
  {:canonical-path! index/canonical-path!
   :default-index-path index/default-index-path
   :load-index! index/load-index!
   :refresh-index! index/refresh-index!
   :read-note! read-note!
   :config! config/load-settings!
   :now! #(str (java.time.Instant/now))})

(defn- global-options [arguments]
  (loop [remaining arguments
         options {}]
    (case (first remaining)
      "--vault" (recur (drop 2 remaining) (assoc options :vault (second remaining)))
      "--index" (recur (drop 2 remaining) (assoc options :index (second remaining)))
      [options remaining])))

(defn- search-options [arguments]
  (loop [remaining arguments
         options {}]
    (if (empty? remaining)
      options
      (let [[flag value & more] remaining]
        (when (and (#{"--type" "--tag" "--limit"} flag) (nil? value))
          (throw (ex-info "Search option requires a value" {:option flag})))
        (case flag
          "--type" (recur more (assoc options :type value))
          "--tag" (recur more (assoc options :tag value))
          "--limit" (recur more (assoc options :limit (Long/parseLong value)))
          (throw (ex-info "Unknown search option" {:option flag})))))))

(def ^:private indexed-commands #{"index" "related" "stats" "search"})

(defn- environment-vault [boundaries]
  (if (contains? boundaries :environment-vault)
    (:environment-vault boundaries)
    (System/getenv "OBSIDIAN_VAULT")))

(defn- required-config-paths [command options boundaries]
  (cond-> #{}
    (not (or (:vault options) (environment-vault boundaries))) (conj :vault)
    (and (contains? indexed-commands command) (not (:index options))) (conj :index-path)))

(defn- caller-path [boundaries path]
  (let [path-object (.toPath (io/file path))]
    (if (.isAbsolute path-object)
      (.normalize path-object)
      (let [caller-cwd (or (:caller-cwd boundaries)
                           (System/getenv "OBSIDIAN_KNOWLEDGE_CALLER_CWD")
                           (System/getProperty "user.dir"))]
        (.normalize (.resolve (Paths/get caller-cwd (make-array String 0)) path-object))))))

(defn- command-vault! [options boundaries]
  (let [option-vault (:vault options)
        environment-vault (environment-vault boundaries)
        configured-vault (get-in boundaries [:settings :vault])
        vault (or option-vault environment-vault configured-vault)]
    (when-not vault
      (throw (ex-info "Provide --vault, OBSIDIAN_VAULT or :vault in config.local.edn" {:error :missing-vault})))
    ((:canonical-path! boundaries)
     (if (or option-vault environment-vault)
       (caller-path boundaries vault)
       (.toPath (io/file vault))))))

(defn- command-context! [options boundaries]
  (let [vault-path (command-vault! options boundaries)
        configured-index (get-in boundaries [:settings :index])
        index-root (get-in boundaries [:settings :index-root])
        index-path (cond
                     (:index options) (caller-path boundaries (:index options))
                     configured-index (.normalize (.toAbsolutePath (.toPath (io/file configured-index))))
                     :else ((:default-index-path boundaries) vault-path index-root))]
    {:vault-path vault-path
     :index-path index-path}))

(defn- vault-catalog! [{:keys [vault-path index-path]} boundaries]
  (let [catalog ((:load-index! boundaries) index-path)]
    (when-not catalog
      (throw (ex-info "No index found. Run the index command first" {:index (str index-path)})))
    (when-not (= (str vault-path) (:vault catalog))
      (throw (ex-info "The index belongs to a different vault" {:index (str index-path)})))
    catalog))

(defn run-command!
  ([arguments] (run-command! arguments default-boundaries))
  ([arguments boundaries]
   (let [[options remaining] (global-options arguments)
         command (first remaining)
         required-paths (required-config-paths command options boundaries)
         settings (or (:settings boundaries)
                      (when-let [load-config! (:config! boundaries)] (load-config! required-paths))
                      {})
         boundaries (assoc boundaries :settings settings)]
     (case command
       "index"
       (let [context (command-context! options boundaries)
             catalog ((:refresh-index! boundaries) (:vault-path context) (:index-path context) (:now! boundaries))]
         {:command :index
          :vault (:vault catalog)
          :index (str (:index-path context))
          :generated-at (:generated-at catalog)
          :note-count (count (:notes catalog))})

       "related"
       (let [relative-path (second remaining)
             _ (when-not relative-path (throw (ex-info "Related requires a note path" {:error :missing-path})))
             context (command-context! options boundaries)
             catalog (vault-catalog! context boundaries)]
         (notes/related-notes (vals (:notes catalog)) relative-path))

       "stats"
       (let [context (command-context! options boundaries)
             catalog (vault-catalog! context boundaries)
             catalog-notes (vals (:notes catalog))]
         {:generated-at (:generated-at catalog)
          :note-count (count catalog-notes)
          :link-count (reduce + (map #(count (:links %)) catalog-notes))
          :types (frequencies (map #(or (:type %) "untyped") catalog-notes))})

       "show"
       (let [relative-path (second remaining)
             _ (when-not relative-path (throw (ex-info "Show requires a note path" {:error :missing-path})))
             vault-path (command-vault! options boundaries)]
         ((:read-note! boundaries) vault-path relative-path))

       "search"
       (let [query (second remaining)
             _ (when-not query (throw (ex-info "Search requires a query" {:error :missing-query})))
             context (command-context! options boundaries)
             catalog (vault-catalog! context boundaries)
             search-settings (search-options (drop 2 remaining))
             answer (notes/search-notes
                     (vals (:notes catalog))
                     (assoc search-settings
                            :query query
                            :limit (or (:limit search-settings)
                                       (get-in boundaries [:settings :default-limit])
                                       10)))]
         (assoc answer :index-generated-at (:generated-at catalog)))

       (throw (ex-info "Unknown command" {:command command}))))))

(defn main! [arguments]
  (prn (run-command! arguments)))

(defn -main [& arguments]
  (try
    (main! arguments)
    (catch clojure.lang.ExceptionInfo exception
      (binding [*out* *err*]
        (println (.getMessage exception) (pr-str (ex-data exception))))
      (System/exit 2))))
