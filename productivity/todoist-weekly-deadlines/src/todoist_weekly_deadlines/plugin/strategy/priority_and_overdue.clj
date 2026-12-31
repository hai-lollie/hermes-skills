(ns todoist-weekly-deadlines.plugin.strategy.priority-and-overdue
  (:require [todoist-weekly-deadlines.logic.strategy.priority-and-overdue :as priority-and-overdue]))

(def strategy
  "Overdue tasks, the most important first."
  {:name       :priority-and-overdue
   :about      "Overdue tasks, the most important first"
   :needs      #{}
   :candidates priority-and-overdue/candidates})
