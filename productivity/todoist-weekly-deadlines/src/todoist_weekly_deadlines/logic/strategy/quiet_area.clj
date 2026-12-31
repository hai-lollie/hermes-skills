(ns todoist-weekly-deadlines.logic.strategy.quiet-area
  (:require [todoist-weekly-deadlines.logic.order :as order]))

(defn- area
  "The section a task lives in, or its project when it has no section."
  [{:keys [section project]}]
  (or section project))

(defn candidates
  "The tasks of the area where nothing was finished for the longest time first."
  [{:keys [today tasks finished]}]
  (let [last-finished (reduce (fn [latest {:keys [finished-at] :as done}]
                                (assoc latest (area done) finished-at))
                              {} (sort-by :finished-at finished))]
    (sort-by (juxt #(last-finished (area %) "") order/importance (partial order/days-away today) :title) tasks)))
