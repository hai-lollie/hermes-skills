(ns todoist-weekly-deadlines.plugin.strategy.next-step
  (:require [todoist-weekly-deadlines.logic.strategy.next-step :as next-step]))

(def strategy
  "The first open step of each numbered series."
  {:name       :next-step
   :about      "The first open step of each numbered series"
   :needs      #{}
   :candidates next-step/candidates})
