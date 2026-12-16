(ns proton-drive.fake-drive
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]))

(defn- fixture-json
  "Read one captured Drive CLI JSON fixture as a node template."
  [file-name]
  (json/read-str (slurp (io/resource (str "drive-cli/" file-name)))))

(defn- file-node
  "Shape one stored file like the Drive CLI's info output."
  [node-name content]
  (-> (fixture-json "info-file.json")
      (assoc-in ["name" "value"] node-name)
      (assoc-in ["activeRevision" "claimedSize"] (count (.getBytes ^String content "UTF-8")))))

(defn- folder-node
  "Shape one folder like the Drive CLI's info output."
  [node-name]
  (assoc-in (fixture-json "info-folder.json") ["name" "value"] node-name))

(defn- node-json
  "Render the stored node at a path as Drive CLI JSON."
  [drive path]
  (let [{:keys [type content]} (get drive path)
        node-name (last (str/split path #"/"))]
    (if (= :file type) (file-node node-name content) (folder-node node-name))))

(def ^:private glob-characters #"[*?\[{]")

(defn- segment-pattern
  "Translate one path segment of the glob subset the Drive CLI honours into a regular expression."
  [segment]
  (re-pattern (str/replace segment #"\[[^\]]+\]|\*|\?|[^\[*?]+"
                           (fn [token]
                             (cond
                               (= "*" token) "[^/]*"
                               (= "?" token) "[^/]"
                               (str/starts-with? token "[")
                               (str "[" (java.util.regex.Pattern/quote (subs token 1 (dec (count token)))) "]")
                               :else (java.util.regex.Pattern/quote token))))))

(defn- local-matches
  "Resolve a local path argument like CLI 0.9.0: expanded as a glob when it has glob characters."
  [local-path]
  (if-not (re-find glob-characters local-path)
    [local-path]
    (filter #(.exists (io/file %))
            (reduce (fn [candidates segment]
                      (if (re-find glob-characters segment)
                        (for [candidate candidates
                              child (or (.list (io/file (if (str/blank? candidate) "/" candidate))) [])
                              :when (re-matches (segment-pattern segment) child)]
                          (str candidate "/" child))
                        (map #(str % "/" segment) candidates)))
                    [""]
                    (rest (str/split local-path #"/"))))))

(defn- download-name
  "Rename a downloaded node like CLI 0.9.0: <>:\"|?*\\ and control characters become underscores."
  [node-name]
  (str/replace node-name #"[<>:\"|?*\\\x00-\x1f]" "_"))

(defn- no-match
  "Answer like the CLI when a local glob matches nothing."
  [local-path]
  {:exit 1 :out "" :err (str "No paths matched: " local-path "\n")})

(defn- answer
  "Answer one Drive CLI command against the in-memory Drive."
  [drive [_ action & options] environment]
  (let [paths (remove #(str/starts-with? % "-") options)
        not-found (fn [path] {:exit 1 :out "" :err (str "Node not found: " (last (str/split path #"/")) "\n")})]
    (cond
      (not= "pass" (environment "PROTON_DRIVE_CREDENTIALS_STORE"))
      {:exit 1 :out "" :err "You need to login first\n"}
      (= "info" action)
      (let [path (last paths)]
        (if (contains? @drive path)
          {:exit 0 :out (json/write-str (node-json @drive path)) :err ""}
          (not-found path)))
      (= "list" action)
      (let [path (last paths)
            children (sort (filter #(= path (str/join "/" (butlast (str/split % #"/")))) (keys @drive)))]
        {:exit 0 :out (json/write-str (mapv #(node-json @drive %) children)) :err ""})
      (= "create-folder" action)
      (let [[parent folder-name] paths
            path (str parent "/" folder-name)]
        (if (contains? @drive path)
          {:exit 1 :out "" :err "A file or folder with that name already exists\n"}
          (do (swap! drive assoc path {:type :folder})
              {:exit 0 :out (json/write-str (folder-node folder-name)) :err ""})))
      (= "upload" action)
      (let [[local-argument parent] (remove #{"merge" "skip" "replace"} paths)
            strategy (second (drop-while #(not= "-f" %) options))]
        (if-let [local-path (first (local-matches local-argument))]
          (let [path (str parent "/" (.getName (io/file local-path)))
                content (slurp local-path)
                existing (get @drive path)]
            (if (and existing (or (= "skip" strategy) (= content (:content existing))))
              {:exit 0 :out (slurp (io/resource "drive-cli/upload-skipped.json")) :err ""}
              (do (swap! drive assoc path {:type :file :content content})
                  {:exit 0 :out (slurp (io/resource "drive-cli/upload-transferred.json")) :err ""})))
          (no-match local-argument)))
      (= "download" action)
      (let [[path local-argument] (remove #{"remove" "rename" "skip"} paths)
            local-folder (first (local-matches local-argument))
            target (when local-folder (io/file local-folder (download-name (last (str/split path #"/")))))]
        (cond
          (nil? local-folder) (no-match local-argument)
          (not (contains? @drive path)) (not-found path)
          (= :folder (:type (get @drive path))) (do (.mkdirs target)
                                                    {:exit 0 :err ""
                                                     :out (slurp (io/resource "drive-cli/upload-transferred.json"))})
          :else (do (spit target (:content (get @drive path)))
                    {:exit 0 :out (slurp (io/resource "drive-cli/upload-transferred.json")) :err ""}))))))

(defn fake-drive-runner!
  "Build a fake Drive CLI runner over an atom of paths to files and folders."
  [drive calls]
  (fn [{:keys [arguments environment]}]
    (swap! calls conj arguments)
    (answer drive arguments environment)))

(defn drive-with
  "Seed an in-memory Drive whose root folder holds the given paths."
  [entries]
  (atom (merge {"/my-files" {:type :folder}} entries)))
