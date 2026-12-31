(ns todoist-weekly-deadlines.logic.task
  (:require [clojure.string :as str]
            [todoist-weekly-deadlines.logic.calendar :as calendar])
  (:import [java.util.regex Pattern]))

(defn- filled-text?
  "Tell whether a value is text with something in it."
  [value]
  (and (string? value) (not (str/blank? value))))

(defn- whole?
  "Tell whether an answer holds a task the commands can read."
  [{:keys [id content description labels] :as answer}]
  (and (map? answer)
       (filled-text? id)
       (string? content)
       (or (nil? description) (string? description))
       (or (nil? labels) (and (sequential? labels) (every? string? labels)))))

(defn readable?
  "Tell whether these are Todoist tasks, each one whole."
  [answers]
  (and (sequential? answers) (every? #(and (map? %) (whole? %)) answers)))

(defn- cut?
  "Tell whether Todoist gave only the beginning of a description."
  [{:keys [description descriptionPreview]}]
  (and (nil? description) (some? descriptionPreview)))

(defn- once-each
  "Every task once, preferring the copy that has its whole description."
  [answers]
  (vals (reduce (fn [by-id {:keys [id] :as answer}]
                  (cond-> by-id
                    (or (not (by-id id)) (cut? (by-id id))) (assoc id answer)))
                {} answers)))

(defn- excluded?
  "Tell whether a task has a label that keeps it off the card."
  [{:keys [excluded-labels]} {:keys [labels]}]
  (boolean (some (set excluded-labels) labels)))

(defn- field-deadline
  "What the deadline field says, on an account that has one."
  [{:keys [deadlines-in]} {:keys [deadlineDate]}]
  (when (= :field deadlines-in) deadlineDate))

(defn- described-deadline
  "What follows the last marker in a description, or nil without a marker."
  [marker {:keys [description]}]
  (->> (str description)
       (re-seq (re-pattern (str "(?iu)" (Pattern/quote marker) "\\s*(\\d{4}-\\d{2}-\\d{2})?")))
       last
       (#(when % (str (second %))))))

(defn- read-task
  "A task with its deadline, or its due date, and whether a date could not be read."
  [{:keys [deadline-marker]} {:keys [timezone] :as account} {:keys [id content dueDate priority labels] :as answer}]
  (let [dates (remove nil? [(or (field-deadline account answer) (described-deadline deadline-marker answer)) dueDate])
        days (map #(calendar/day-of timezone %) dates)
        title (-> content (str/replace #"\[([^\]]*)\]\([^)]*\)" "$1") (str/replace #"\s+" " ") str/trim)]
    {:unreadable? (boolean (some nil? days))
     :task {:id id :title (if (= "" title) "Untitled task" title) :day (first (remove nil? days))
            :priority priority :labels (vec labels)}}))

(defn tasks
  "The tasks that may go on the card, the ids kept off it, and those with a bad date."
  [settings account answers]
  (let [{out true in false} (group-by #(excluded? settings %) (once-each answers))
        read-tasks (map #(read-task settings account %) in)]
    {:tasks (mapv :task read-tasks)
     :excluded (set (map :id out))
     :unreadable (mapv (comp :id :task) (filter :unreadable? read-tasks))}))

(defn unread
  "The ids of tasks whose deadline may hide in the part of a description that was cut."
  [settings account answers]
  (->> (once-each answers)
       (filter cut?)
       (remove #(or (excluded? settings %) (field-deadline account %)))
       (mapv :id)))
