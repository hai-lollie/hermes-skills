(ns todoist-weekly-deadlines.tasks
  (:import [java.time LocalDate]))

(def today
  "A Thursday."
  (LocalDate/parse "2026-12-31"))

(defn task
  "A task as the strategies see it, due on a day or on none, with some fields changed."
  [id day & {:as fields}]
  (merge {:id id :title (str "Task " id) :day (some-> day LocalDate/parse) :priority "p3" :labels []} fields))

(defn ids
  "The ids of some tasks, in their order."
  [tasks]
  (mapv :id tasks))
