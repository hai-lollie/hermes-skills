(ns todoist-weekly-deadlines.logic.week
  (:require [todoist-weekly-deadlines.logic.order :as order]))

(defn deadlines
  "The tasks that end from today to the last day of the week, the nearest first."
  [today week-end tasks]
  (vec (order/by-day (filter #(order/within? today week-end %) tasks))))
