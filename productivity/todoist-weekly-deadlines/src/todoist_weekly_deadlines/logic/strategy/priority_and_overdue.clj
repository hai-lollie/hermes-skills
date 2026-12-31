(ns todoist-weekly-deadlines.logic.strategy.priority-and-overdue
  (:require [todoist-weekly-deadlines.logic.order :as order]))

(defn candidates
  "The overdue tasks by priority, among equals the most recently overdue first."
  [{:keys [today tasks]}]
  (->> tasks
       (filter #(order/overdue? today %))
       (sort-by (juxt order/importance #(order/days-away today %) :title))))
