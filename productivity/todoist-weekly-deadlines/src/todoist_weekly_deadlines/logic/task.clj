(ns todoist-weekly-deadlines.logic.task
  (:require [clojure.string :as str]
            [todoist-weekly-deadlines.logic.calendar :as calendar])
  (:import [java.util Locale]
           [java.util.regex Pattern]))

(defn- text-or-none?
  "Tell whether a value is text or missing."
  [value]
  (or (nil? value) (string? value)))

(defn- whole?
  "Tell whether an answer holds a task the commands can read."
  [{:keys [id content labels priority checked isUncompletable] :as answer}]
  (and (map? answer)
       (string? id)
       (re-matches #"[\w-]+" id)
       (string? content)
       (every? #(text-or-none? (% answer)) [:description :descriptionPreview :dueDate :deadlineDate :duration
                                            :projectId :sectionId :parentId :completedAt])
       (every? #(contains? #{nil true false} %) [checked isUncompletable])
       (contains? #{nil "p1" "p2" "p3" "p4"} priority)
       (or (nil? labels) (and (sequential? labels) (every? string? labels)))))

(defn readable?
  "Tell whether these are Todoist tasks, each one whole."
  [answers]
  (and (sequential? answers) (every? whole? answers)))

(defn- filled
  "A text with something in it, or nil."
  [value]
  (when (and (string? value) (not (str/blank? value))) value))

(defn- cut?
  "Tell whether Todoist gave only the beginning of a description."
  [{:keys [description descriptionPreview]}]
  (boolean (and (filled descriptionPreview) (not (filled description)))))

(defn- out?
  "A check for answers that are no open task of the user's choice."
  [{:keys [excluded-labels excluded-projects]}]
  (let [label? (set excluded-labels)
        project? (set excluded-projects)]
    (fn [{:keys [labels projectId checked isUncompletable content]}]
      (boolean (or checked
                   isUncompletable
                   (str/starts-with? content "* ")
                   (project? projectId)
                   (some label? labels))))))

(defn- open-tasks
  "The newest copy of every task by id, without those that any copy keeps off the card."
  [settings answers]
  (let [keeps-off? (out? settings)]
    (->> (vals (group-by :id answers))
         (remove #(some keeps-off? %))
         (map peek)
         (sort-by :id))))

(defn- field-deadline
  "What the deadline field says, on an account that has one."
  [{:keys [deadlines-in]} {:keys [deadlineDate]}]
  (when (= :field deadlines-in) (filled deadlineDate)))

(defn- marked-date
  "A reader of what follows the last marker on its line, or nil without a marker."
  [marker]
  (let [pattern (re-pattern (str "(?iu)" (Pattern/quote marker) "(?=[\\t\\p{Zs}*_]*([^\\s\\p{Z}]*))"))]
    (fn [{:keys [description]}]
      (when-let [[_ word] (last (re-seq pattern (str description)))]
        (str/replace word #"(?<![^\p{L}\p{N}])[^\p{L}\p{N}]+$" "")))))

(defn- minutes
  "The length of a Todoist duration such as 1h30m, or nil when it names none."
  [duration]
  (when-let [[_ & parts] (some->> (filled duration) (re-matches #"(?:(\d{1,4})d)?(?:(\d{1,4})h)?(?:(\d{1,4})m)?"))]
    (reduce + (map #(* (or (some-> %1 parse-long) 0) %2) parts [1440 60 1]))))

(defn- plain-title
  "A title as one line, without link addresses, unseen signs and turned text."
  [content]
  (let [title (-> content
                  (str/replace #"\[([^\[\]]*)\]\([^()]*+(?:\([^()]*+\)[^()]*+)*+\)" "$1")
                  (str/replace #"[\p{Cc}\p{Zl}\p{Zp}]" " ")
                  (str/replace #"[\u200b\u200e\u200f\u202a-\u202e\u2060\u2066-\u2069\ufeff]" "")
                  (str/replace #"[\s\p{Z}]+" " ")
                  str/trim)]
    (if (= "" title) "Untitled task" title)))

(defn- dated
  "A task with its deadline, or its due date, and whether a date could not be read."
  [marked {:keys [timezone] :as account}
   {:keys [id content dueDate priority labels projectId sectionId parentId duration] :as answer}]
  (let [deadline (or (field-deadline account answer) (marked answer))
        days [(some-> deadline calendar/day-named) (some->> (filled dueDate) (calendar/day-of timezone))]]
    {:unreadable? (boolean (or (and deadline (nil? (first days))) (and (filled dueDate) (nil? (second days)))))
     :task        {:id id :title (plain-title content) :day (first (remove nil? days)) :priority priority
                   :labels (vec labels) :project projectId :section sectionId :parent parentId
                   :minutes (minutes duration)}}))

(defn tasks
  "The open tasks that may go on the card, and the ids of those with a bad date."
  [settings account answers]
  (let [marked (marked-date (:deadline-marker settings))
        found (mapv #(dated marked account %) (open-tasks settings answers))]
    {:tasks      (mapv :task found)
     :unreadable (mapv (comp :id :task) (filter :unreadable? found))}))

(defn unread
  "The ids of tasks whose deadline may hide in the part of a description that was cut."
  [settings account answers]
  (->> (open-tasks settings answers)
       (filter #(and (cut? %) (not (field-deadline account %))))
       (mapv :id)))

(defn finished
  "The finished tasks with their place and the moment they were finished."
  [answers]
  (vec (for [{:keys [id projectId sectionId parentId labels completedAt]} answers
             :when (filled completedAt)]
         {:id id :project projectId :section sectionId :parent parentId :labels (vec labels)
          :finished-at completedAt})))

(defn named
  "The one task with this id or title, or whose title holds these words; nil for several."
  [tasks words]
  (let [lower #(.toLowerCase ^String % Locale/ROOT)
        wanted (lower words)
        only (fn [fits?] (let [[found & more] (filter fits? tasks)] (when-not more found)))]
    (or (only #(= words (:id %)))
        (only #(= wanted (lower (:title %))))
        (only #(str/includes? (lower (:title %)) wanted)))))
