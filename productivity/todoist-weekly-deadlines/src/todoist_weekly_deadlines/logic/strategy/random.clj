(ns todoist-weekly-deadlines.logic.strategy.random
  (:import [java.time LocalDate]
           [java.util ArrayList Collections Random]))

(defn candidates
  "The tasks in an order drawn once a day."
  [{:keys [^LocalDate today tasks]}]
  (let [drawn (ArrayList. ^java.util.Collection (sort-by :id tasks))]
    (Collections/shuffle drawn (Random. (.toEpochDay today)))
    (vec drawn)))
