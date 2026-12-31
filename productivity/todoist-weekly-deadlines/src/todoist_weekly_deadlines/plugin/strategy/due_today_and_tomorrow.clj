(ns todoist-weekly-deadlines.plugin.strategy.due-today-and-tomorrow
  (:require [todoist-weekly-deadlines.logic.strategy.due-today-and-tomorrow :as due-today-and-tomorrow]))

(def strategy
  "Tasks that end today or tomorrow."
  {:name       :due-today-and-tomorrow
   :about      "Tasks that end today or tomorrow"
   :needs      #{}
   :candidates due-today-and-tomorrow/candidates})
