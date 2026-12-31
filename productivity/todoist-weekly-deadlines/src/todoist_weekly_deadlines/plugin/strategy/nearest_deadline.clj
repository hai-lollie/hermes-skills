(ns todoist-weekly-deadlines.plugin.strategy.nearest-deadline
  (:require [todoist-weekly-deadlines.logic.strategy.nearest-deadline :as nearest-deadline]))

(def strategy
  "The next deadline within the days looked ahead."
  {:name       :nearest-deadline
   :about      "The next deadline within the days looked ahead"
   :needs      #{}
   :candidates nearest-deadline/candidates})
