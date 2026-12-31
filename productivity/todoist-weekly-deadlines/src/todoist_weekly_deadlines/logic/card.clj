(ns todoist-weekly-deadlines.logic.card
  (:require [clojure.string :as str]
            [todoist-weekly-deadlines.logic.calendar :as calendar])
  (:import [java.util UUID]))

(def subject
  "What tells this card apart from others, so that a refresh changes it instead of adding one."
  "todoist:focus-and-week-deadlines")

(def ^:private most-rows "The most rows Conduit draws in a table." 50)

(def ^:private longest-cell "The most characters Conduit keeps in a cell." 80)

(defn- fitted
  "A title that fits its cell, never cut through the middle of a character."
  [^String title]
  (if (<= (.codePointCount title 0 (count title)) longest-cell)
    title
    (str (subs title 0 (.offsetByCodePoints title 0 (dec longest-cell))) "…")))

(defn- none-this-week
  "What is said of a week without deadlines."
  [{:keys [today week-end]}]
  (str "No deadlines through " (calendar/shown today week-end)))

(defn- week-rows
  "The rows of this week's deadlines that fit in the room left."
  [{:keys [today deadlines] :as selected} room]
  (let [left-out (- (count deadlines) (dec room))
        row (fn [{:keys [title day]}] ["This week" (fitted title) (calendar/shown today day)])]
    (cond
      (empty? deadlines) [["This week" (none-this-week selected) "–"]]
      (<= (count deadlines) room) (map row deadlines)
      :else (concat (map row (take (dec room) deadlines))
                    [["This week" (str "+" left-out " more in Todoist") "–"]]))))

(defn- rows
  "The rows of the whole table: the top tasks first, right after them the week."
  [{:keys [today top] :as selected}]
  (into (vec (map-indexed (fn [index {:keys [title day]}]
                            [(str "Top " (inc index)) (fitted title) (calendar/shown today day)])
                          top))
        (week-rows selected (- most-rows (count top)))))

(defn card
  "The Pulse card for a selection, as Conduit's own card checker takes it."
  [title {:keys [today week-end top deadlines] :as selected}]
  {:title title
   :why "Today's top Todoist tasks, then every deadline that ends this week."
   :entry {:line (str "Todoist: top " (count top) " and " (count deadlines)
                      (if (= 1 (count deadlines)) " deadline" " deadlines") " this week")
           :detail (str "Deadlines through " (calendar/shown today week-end) ".")
           :shape "drawn"
           :facts {:body {:type "table"
                          :title title
                          :table {:columns ["Group" "Task" "Deadline"] :rows (rows selected)}}}
           :actions []
           :subject subject}})

(defn- top-line
  "A top task as a line of a numbered list, with its day and the strategy that found it."
  [today index {:keys [title day strategy]}]
  (str (inc index) ". " title " (" (calendar/shown today day) ", " (str/replace (name strategy) "-" " ") ")"))

(defn text
  "The selection in words, for a written brief or the Inbox."
  [{:keys [today top deadlines] :as selected}]
  (str/join "\n" (concat [(if (seq top) (str "**Top " (count top) "**") "**Top tasks**")]
                         (or (seq (map-indexed (partial top-line today) top)) ["- The strategies found no task"])
                         ["" "**Deadlines this week**"]
                         (or (seq (map (fn [{:keys [title day]}] (str "- " title " (" (calendar/shown today day) ")"))
                                       deadlines))
                             [(str "- " (none-this-week selected))]))))

(defn report
  "The selection for the Inbox. The same title and text on the same day keep their id."
  [title {:keys [today] :as selected}]
  (let [body (text selected)
        digest (UUID/nameUUIDFromBytes (.getBytes (str title "\n" body) "UTF-8"))]
    {:title title :body body :id (str "todoist-week:" today ":" digest)}))
