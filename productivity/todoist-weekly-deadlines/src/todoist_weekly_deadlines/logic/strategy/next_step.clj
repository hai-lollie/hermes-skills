(ns todoist-weekly-deadlines.logic.strategy.next-step
  (:require [todoist-weekly-deadlines.logic.order :as order])
  (:import [java.util Locale]))

(defn- numbered
  "The series and number a title starts with, and whether it is clearly a step."
  [title]
  (if-let [[_ zero number sign] (re-find #"^(0*)(\d{1,3})([:.,)]?) " title)]
    {:series "" :number (parse-long number) :clear? (not= "" (str zero sign))}
    (when-let [[_ series number] (re-find #"^(.*?) 0*(\d{1,3})[:.,)] " title)]
      {:series (.toLowerCase ^String series Locale/ROOT) :number (parse-long number) :clear? true})))

(defn- step
  "A task with its place in a series, or nil when its title has no number."
  [{:keys [title project section parent] :as task}]
  (when-let [{:keys [series number clear?]} (numbered title)]
    {:series [project section parent series] :number number :clear? clear? :task task}))

(defn candidates
  "The first open step of every numbered series, the most pressing first."
  [{:keys [today tasks]}]
  (let [pressing-first #(sort-by (juxt order/importance (partial order/days-away today) :title) %)]
    (->> (keep step (pressing-first tasks))
         (group-by :series)
         vals
         (filter #(some :clear? %))
         (map #(:task (first (sort-by :number %))))
         pressing-first)))
