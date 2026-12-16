(ns proton-drive.logic.drive-cli
  (:require [clojure.string :as str]))

(defn cli-path
  "Place a validated Drive path under the Proton Drive CLI root folder."
  [remote-prefix remote-path]
  (if (str/blank? remote-path)
    remote-prefix
    (str remote-prefix "/" remote-path)))

(defn node-metadata
  "Normalize one Drive CLI node into existence, type, name and plaintext size."
  [node]
  (let [node-type (keyword (get node "type"))
        metadata {:exists? true :type node-type :name (get-in node ["name" "value"])}]
    (if (= :file node-type)
      (assoc metadata :size (get-in node ["activeRevision" "claimedSize"]))
      metadata)))

(defn listing
  "Normalize a Drive CLI folder listing into names, types and file sizes."
  [nodes]
  (mapv #(dissoc (node-metadata %) :exists?) nodes))

(defn missing-node?
  "Tell whether a Drive CLI outcome is its refusal for an absent node."
  [{:keys [exit err]}]
  (and (= 1 exit) (str/starts-with? (str err) "Node not found")))

(defn literal-local-path
  "Escape glob characters so the Drive CLI treats a local path literally."
  [local-path]
  (str/replace local-path #"[*?\[{]" #(str "[" % "]")))

(defn upload-request
  "Build Drive CLI upload arguments that merge folders and skip or replace one literal file."
  [local-path parent-path replace?]
  ["filesystem" "upload" "--json" "-t" "-d" "merge" "-f" (if replace? "replace" "skip")
   (literal-local-path local-path) parent-path])

(defn upload-transferred?
  "Tell whether a Drive CLI upload summary transferred a file without failures."
  [summary]
  (and (pos? (get summary "transferredItems" 0)) (zero? (get summary "failedItems" 0))))
