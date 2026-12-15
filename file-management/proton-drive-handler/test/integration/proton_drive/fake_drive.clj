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
      (let [[local-path parent] (remove #{"merge" "skip" "replace"} paths)
            strategy (second (drop-while #(not= "-f" %) options))
            path (str parent "/" (.getName (io/file local-path)))
            content (slurp local-path)
            existing (get @drive path)]
        (if (and existing (or (= "skip" strategy) (= content (:content existing))))
          {:exit 0 :out (slurp (io/resource "drive-cli/upload-skipped.json")) :err ""}
          (do (swap! drive assoc path {:type :file :content content})
              {:exit 0 :out (slurp (io/resource "drive-cli/upload-transferred.json")) :err ""})))
      (= "download" action)
      (let [[path local-folder] (remove #{"remove" "rename" "skip"} paths)]
        (if-let [{:keys [content]} (get @drive path)]
          (do (spit (io/file local-folder (last (str/split path #"/"))) content)
              {:exit 0 :out (slurp (io/resource "drive-cli/upload-transferred.json")) :err ""})
          (not-found path))))))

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
