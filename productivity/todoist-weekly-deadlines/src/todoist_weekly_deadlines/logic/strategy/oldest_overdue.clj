(ns todoist-weekly-deadlines.logic.strategy.oldest-overdue
  (:require [todoist-weekly-deadlines.logic.order :as order]))

(defn candidates
  "The overdue tasks, the longest overdue first."
  [{:keys [today tasks]}]
  (order/by-day (filter #(order/overdue? today %) tasks)))
