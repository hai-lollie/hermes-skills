(ns todoist-weekly-deadlines.logic.strategy.due-today-and-tomorrow
  (:require [todoist-weekly-deadlines.logic.order :as order]))

(defn candidates
  "The tasks that end today or tomorrow."
  [{:keys [today tasks]}]
  (order/by-day (filter #(order/within? today (.plusDays today 1) %) tasks)))
