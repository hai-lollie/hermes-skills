(ns todoist-weekly-deadlines.plugin.strategy.oldest-overdue
  (:require [todoist-weekly-deadlines.logic.strategy.oldest-overdue :as oldest-overdue]))

(def strategy
  "Overdue tasks, the longest overdue first."
  {:name       :oldest-overdue
   :about      "Overdue tasks, the longest overdue first"
   :needs      #{}
   :candidates oldest-overdue/candidates})
