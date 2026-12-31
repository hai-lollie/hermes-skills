(ns todoist-weekly-deadlines.plugin.strategy.quiet-area
  (:require [todoist-weekly-deadlines.logic.strategy.quiet-area :as quiet-area]))

(def strategy
  "Tasks where nothing was finished for the longest time."
  {:name       :quiet-area
   :about      "Tasks where nothing was finished for the longest time"
   :needs      #{:finished-tasks}
   :candidates quiet-area/candidates})
