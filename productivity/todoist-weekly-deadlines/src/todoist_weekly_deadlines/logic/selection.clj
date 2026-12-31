(ns todoist-weekly-deadlines.logic.selection
  (:import [java.time LocalDate]
           [java.time.temporal ChronoUnit]))

(defn- priority-order
  "Where a priority sorts; a task without one goes last."
  [{:keys [priority]}]
  (or priority "p9"))

(defn deadlines
  "The tasks that end from today to the last day of the week, the nearest first."
  [^LocalDate today ^LocalDate week-end tasks]
  (->> tasks
       (filter (fn [{:keys [^LocalDate day]}]
                 (and day (not (.isBefore day today)) (not (.isAfter day week-end)))))
       (sort-by (juxt :day priority-order :title))
       vec))

(defn- days-away
  "How many days lie between today and a task's day; a task without one is far away."
  [today {:keys [day]}]
  (if day
    (abs (.between ChronoUnit/DAYS today day))
    Long/MAX_VALUE))

(defn offer
  "The tasks to pick a focus from, the most pressing first, and how many are left out."
  [today most tasks]
  {:offered (vec (take most (sort-by (juxt priority-order #(days-away today %) :title) tasks)))
   :left-out (max 0 (- (count tasks) most))})

(defn focus
  "The picked tasks in the order they were picked, or why the pick is refused."
  [most tasks excluded ids]
  (let [by-id (into {} (map (juxt :id identity)) tasks)
        out (filterv excluded ids)
        unknown (filterv #(not (or (by-id %) (excluded %))) ids)]
    (cond
      (and (empty? ids) (seq tasks)) {:refused :no-focus-task}
      (> (count ids) most) {:refused :too-many-focus-tasks :max most}
      (not= (count ids) (count (set ids))) {:refused :repeated-focus-task}
      (seq out) {:refused :excluded-focus-task :ids out}
      (seq unknown) {:refused :unknown-focus-task :ids unknown}
      :else {:focus (mapv by-id ids)})))
