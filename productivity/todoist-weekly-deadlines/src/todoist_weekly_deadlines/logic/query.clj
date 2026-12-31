(ns todoist-weekly-deadlines.logic.query
  (:import [java.time LocalDate]))

(defn account-query
  "The question that tells the account's plan and time zone."
  [settings]
  {:server (get-in settings [:todoist :server]) :tool "user-info" :arguments {}})

(def open-tasks
  "The question for every open task. It has no filter, so that none can leave out a deadline."
  {:tool "find-tasks" :arguments {:limit 100}})

(def ^:private days-back "Days in which finished tasks are looked for; Todoist takes at most 92." 90)

(defn finished-tasks
  "The question for the tasks finished lately."
  [^LocalDate today]
  {:tool      "find-completed-tasks"
   :arguments {:getBy "completion" :since (str (.minusDays today days-back)) :until (str today) :limit 200}})

(defn whole-task-queries
  "The questions that fetch cut tasks with their whole description."
  [ids]
  (mapv (fn [id] {:tool "fetch-object" :arguments {:type "task" :id id}}) ids))
