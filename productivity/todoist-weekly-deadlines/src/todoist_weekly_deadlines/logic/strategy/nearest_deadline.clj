(ns todoist-weekly-deadlines.logic.strategy.nearest-deadline
  (:require [todoist-weekly-deadlines.logic.order :as order]))

(defn candidates
  "The tasks that end within the days looked ahead, the nearest first."
  [{:keys [today settings tasks]}]
  (->> tasks
       (filter #(order/within? today (.plusDays today (get-in settings [:top :days-ahead])) %))
       order/by-day))
