(ns firecrawl-web.plugin.store
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [firecrawl-web.logic.cache :as cache]
            [firecrawl-web.logic.site :as site])
  (:import [java.io IOException]
           [java.nio.channels FileChannel]
           [java.nio.file OpenOption StandardOpenOption]
           [java.time Instant]))

(defn- file-of
  "The path of a copy's description (edn) or of its text (md)."
  [{:keys [dir]} id extension]
  (fs/path dir (str id "." extension)))

(defn- prepare-folder!
  "Create the cache folder for its owner alone, refusing one that others can open."
  [{:keys [dir]}]
  (if (fs/exists? dir)
    (when-not (= "rwx------" (fs/posix->str (fs/posix-file-permissions dir)))
      (throw (ex-info "Others can open the cache folder; chmod 700 makes it private" {:reason :cache-unavailable})))
    (fs/create-dirs dir {:posix-file-permissions "rwx------"})))

(defn- write-whole!
  "Write a file in one step, so that nobody ever reads half of it."
  [{:keys [dir]} file text]
  (let [draft (fs/create-temp-file {:dir dir :prefix "draft" :posix-file-permissions "rw-------"})]
    (try
      (spit (str draft) text)
      (fs/move draft file {:atomic-move true})
      (finally
        (fs/delete-if-exists draft)))))

(defn- description!
  "What was noted about a copy; nil when it is missing or damaged."
  [rules id]
  (let [file (file-of rules id "edn")]
    (try
      (let [described (edn/read-string (slurp (str file)))]
        (when (cache/described? described)
          (assoc described :id id :used-at (.toMillis (fs/last-modified-time file)))))
      (catch IOException _ nil)
      (catch RuntimeException _ nil))))

(defn- copy!
  "A saved copy with its text, noted as used now; nil when it is missing or damaged."
  [rules id ^Instant now]
  (when-let [{:keys [kind bytes] :as entry} (description! rules id)]
    (prepare-folder! rules)
    (let [text-file (file-of rules id "md")]
      (try
        (fs/set-last-modified-time (file-of rules id "edn") (.toEpochMilli now))
        (cond
          (= :search kind) entry
          (= bytes (fs/size text-file)) (assoc entry :text (slurp (str text-file)) :file (str text-file)))
        (catch IOException _ nil)))))

(defn copies!
  "What was noted about every copy, the one saved last first."
  [{:keys [dir] :as rules}]
  (->> (when (fs/directory? dir) (fs/list-dir dir))
       (keep #(second (re-matches #"([0-9a-f]{32})\.edn" (fs/file-name %))))
       (keep #(description! rules %))
       (sort-by :saved-at)
       reverse
       vec))

(defn fresh-copy!
  "A saved copy that has not expired; nil without one, or with the cache switched off."
  [{:keys [enabled] :as rules} id now]
  (when-let [copy (when enabled (copy! rules id now))]
    (when-not (cache/expired? rules copy now)
      copy)))

(defn- remove!
  "Delete copies by their names."
  [rules ids]
  (doseq [id ids
          extension ["edn" "md"]]
    (fs/delete-if-exists (file-of rules id extension))))

(defn- write-copy!
  "Write the text and then the description of a copy; return its text file, if any."
  [rules id entry text ^Instant now]
  (try
    (let [description-file (file-of rules id "edn")
          text-file (file-of rules id "md")]
      (prepare-folder! rules)
      (when text
        (write-whole! rules text-file text))
      (write-whole! rules description-file (pr-str (assoc entry :saved-at (str now))))
      (fs/set-last-modified-time description-file (.toEpochMilli now))
      (remove! rules (cache/ids-to-remove rules (copies! rules) now))
      (when (fs/exists? text-file)
        (str text-file)))
    (catch IOException _ nil)))

(defn save!
  "Keep a result worth keeping in place of its old copy; return its text file, if any."
  [{:keys [enabled max-entry-bytes] :as rules} id {:keys [bytes] :as entry} text now]
  (cond
    (not (cache/worth-saving? rules entry)) (when enabled
                                              (remove! rules [id]))
    (< max-entry-bytes bytes) (throw (ex-info "The result is larger than the cache may keep"
                                              {:reason :result-too-large :bytes bytes :limit max-entry-bytes}))
    :else (write-copy! rules id entry text now)))

(defn- from-sites
  "The copies that came from the given sites, or all of them when none is given."
  [sites copies]
  (filter (fn [{:keys [host]}]
            (or (empty? sites) (and host (some #(site/of-site? host %) sites))))
          copies))

(defn clear!
  "Delete every copy, or those of the given sites, and return how many went."
  [rules sites]
  (let [chosen (from-sites sites (copies! rules))]
    (remove! rules (map :id chosen))
    (count chosen)))

(defn- lock-channel!
  "Open the lock file that a copy shares with few others; nil without a place for it."
  [{:keys [dir] :as rules} id]
  (try
    (prepare-folder! rules)
    (FileChannel/open (fs/path dir (str (subs id 30) ".lock"))
                      (into-array OpenOption [StandardOpenOption/CREATE StandardOpenOption/WRITE]))
    (catch IOException _ nil)))

(defn- one-at-a-time!
  "Do something while no other job does it for the same copy."
  [rules id action!]
  (if-let [channel (lock-channel! rules id)]
    (with-open [^FileChannel held channel]
      (.lock held)
      (action!))
    (action!)))

(defn remembered!
  "Give a fresh copy, or ask anew; when that is refused, an old copy may stand in."
  [{{:keys [enabled stale-if-error] :as rules} :cache} {:keys [now!]} {:keys [ids fresh]} {:keys [from-copy! ask!]}]
  (let [from-fresh-copy! (fn []
                           (when-not fresh
                             (some #(when-let [copy (fresh-copy! rules % (now!))]
                                      (from-copy! copy (cache/age-seconds copy (now!)) nil))
                                   ids)))
        old-copy! (fn [reason]
                    (when (and stale-if-error (not fresh) (cache/old-copy-may-help? reason))
                      (some #(when-let [copy (copy! rules % (now!))]
                               (from-copy! copy (cache/age-seconds copy (now!)) reason))
                            ids)))]
    (if enabled
      (or (from-fresh-copy!)
          (one-at-a-time! rules (first ids)
                          (fn []
                            (or (from-fresh-copy!)
                                (try
                                  (ask!)
                                  (catch clojure.lang.ExceptionInfo refusal
                                    (or (old-copy! (:reason (ex-data refusal)))
                                        (throw refusal))))))))
      (ask!))))

(defn listed!
  "Every copy with its age and whether it expired, for people to read."
  [rules sites ^Instant now]
  (mapv (fn [{:keys [kind about bytes] :as entry}]
          {:kind kind :about about :bytes bytes
           :age-seconds (cache/age-seconds entry now)
           :expired (cache/expired? rules entry now)})
        (from-sites sites (copies! rules))))
