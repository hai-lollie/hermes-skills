(ns todoist-weekly-deadlines.plugin.strategy.random
  (:require [todoist-weekly-deadlines.logic.strategy.random :as random]))

(def strategy
  "A draw that holds for the whole day."
  {:name       :random
   :about      "A draw that holds for the whole day"
   :needs      #{}
   :candidates random/candidates})
