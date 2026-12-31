(ns todoist-weekly-deadlines.logic.order
  (:import [java.time LocalDate]
           [java.time.temporal ChronoUnit]))

(defn importance
  "Where a task's priority sorts; one without a priority goes last."
  [{:keys [priority]}]
  (or priority "p9"))

(defn days-away
  "How many days lie between today and a task's day; without one it is far away."
  [today {:keys [day]}]
  (if day
    (abs (.between ChronoUnit/DAYS today day))
    Long/MAX_VALUE))

(defn overdue?
  "Tell whether a task's day has passed."
  [^LocalDate today {:keys [^LocalDate day]}]
  (boolean (and day (.isBefore day today))))

(defn within?
  "Tell whether a task's day lies between two days, both included."
  [^LocalDate from ^LocalDate to {:keys [^LocalDate day]}]
  (boolean (and day (not (.isBefore day from)) (not (.isAfter day to)))))

(defn by-day
  "Tasks by day, then priority, then title."
  [tasks]
  (sort-by (juxt :day importance :title) tasks))
