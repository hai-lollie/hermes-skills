(ns todoist-weekly-deadlines.logic.account
  (:require [clojure.string :as str]
            [todoist-weekly-deadlines.logic.calendar :as calendar])
  (:import [java.util Locale]))

(def ^:private deadline-homes
  "Where each plan keeps a deadline: only the paid ones have a field for it."
  {"free" :description "pro" :field "business" :field})

(defn- deadline-home
  "Where the account's plan keeps deadlines, or nil for a plan nobody knows."
  [plan]
  (when (string? plan)
    (deadline-homes (str/replace-first (.toLowerCase ^String plan Locale/ROOT) #"^todoist " ""))))

(defn account
  "What the commands need of a Todoist account, or why it cannot be used."
  [settings answer]
  (let [{:keys [plan timezone]} (when (map? answer) answer)
        home (deadline-home plan)
        zone (or (:timezone settings) timezone)]
    (cond
      (nil? home) {:refused :unknown-plan}
      (not (calendar/time-zone? zone)) {:refused :unknown-timezone}
      :else {:deadlines-in home :timezone zone})))

(defn how-to-write
  "How a new deadline is written so that this account keeps it."
  [{:keys [deadlines-in]} marker]
  (if (= :field deadlines-in)
    "Set the task's deadline field (deadlineDate)"
    (str "Add this line to the task description: " marker " YYYY-MM-DD")))
