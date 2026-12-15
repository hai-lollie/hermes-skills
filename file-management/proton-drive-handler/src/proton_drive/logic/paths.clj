(ns proton-drive.logic.paths
  (:require [clojure.string :as str]))

(defn- safe-segment?
  "Require one nonempty filename segment without traversal."
  [segment]
  (and (not (str/blank? segment))
       (not (contains? #{"." ".."} segment))
       (not (str/includes? segment "\\"))
       (not (str/includes? segment "\u0000"))))

(defn join-path
  "Join safe relative path segments beneath a configured Drive root."
  [root relative-path]
  (let [root-segments (str/split root #"/" -1)
        relative-segments (if (str/blank? relative-path) [] (str/split relative-path #"/" -1))]
    (when-not (and (every? safe-segment? root-segments)
                   (every? safe-segment? relative-segments))
      (throw (ex-info "Unsafe Proton Drive path" {:reason :invalid-path})))
    (str/join "/" (concat root-segments relative-segments))))
