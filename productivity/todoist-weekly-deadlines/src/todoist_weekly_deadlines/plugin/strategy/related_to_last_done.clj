(ns todoist-weekly-deadlines.plugin.strategy.related-to-last-done
  (:require [todoist-weekly-deadlines.logic.strategy.related-to-last-done :as related-to-last-done]))

(def strategy
  "Tasks close to the current task, or to the last one finished."
  {:name       :related-to-last-done
   :about      "Tasks close to the current task, or to the last one finished"
   :needs      #{:finished-tasks}
   :candidates related-to-last-done/candidates})
