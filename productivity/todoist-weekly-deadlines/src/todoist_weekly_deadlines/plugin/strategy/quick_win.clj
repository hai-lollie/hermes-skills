(ns todoist-weekly-deadlines.plugin.strategy.quick-win
  (:require [todoist-weekly-deadlines.logic.strategy.quick-win :as quick-win]))

(def strategy
  "Short tasks, or those with a quick label."
  {:name       :quick-win
   :about      "Short tasks, or those with a quick label"
   :needs      #{}
   :candidates quick-win/candidates})
