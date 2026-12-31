(ns todoist-weekly-deadlines.logic.query
  (:require [clojure.string :as str]
            [todoist-weekly-deadlines.logic.calendar :as calendar])
  (:import [java.time LocalDate]
           [java.time.temporal ChronoUnit]))

(def ^:private page-size "The most tasks Todoist gives in one answer." 100)

(defn account-query
  "The question that tells the account's plan and time zone."
  [settings]
  {:server (get-in settings [:todoist :server]) :tool "user-info" :arguments {}})

(defn marker-words
  "The words of a deadline marker; signs have a meaning of their own in a Todoist filter."
  [marker]
  (str/trim (str/replace marker #"[^\p{L}\p{N}]+" " ")))

(defn- matching
  "The question for all tasks that match a Todoist filter."
  [task-filter]
  {:tool "find-tasks" :arguments {:filter task-filter :limit page-size}})

(defn queries
  "The questions that together find every task the card may need."
  [{:keys [week-ends-on focus deadline-marker todoist]} {:keys [deadlines-in]} ^LocalDate today]
  (let [to-week-end (.between ChronoUnit/DAYS today (calendar/week-end today week-ends-on))
        days (inc (max to-week-end (:days-ahead focus)))]
    (into [{:tool "find-tasks-by-date"
            :arguments {:startDate (str today) :daysCount days :overdueOption "exclude-overdue" :limit page-size}}]
          (map matching)
          (concat ["overdue" (str "search: " (marker-words deadline-marker))]
                  (when (= :field deadlines-in) [(str "deadline before: " (.plusDays today days))])
                  (:filters todoist)))))

(defn whole-task-queries
  "The questions that fetch cut tasks with their whole description."
  [ids]
  (mapv (fn [id] {:tool "fetch-object" :arguments {:type "task" :id id}}) ids))
