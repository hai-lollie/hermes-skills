(ns todoist-weekly-deadlines.logic.card
  (:require [clojure.string :as str]
            [todoist-weekly-deadlines.logic.calendar :as calendar]))

(def subject
  "What tells this card apart from others, so that a refresh changes it instead of adding one."
  "todoist:focus-and-week-deadlines")

(def ^:private most-rows "The most rows Conduit draws in a table." 50)

(def ^:private longest-cell "The most characters Conduit keeps in a cell." 80)

(defn- fitted
  "A title that fits its cell, never cut through the middle of a character."
  [^String title]
  (if (<= (count title) longest-cell)
    title
    (let [end (dec longest-cell)]
      (str (subs title 0 (if (Character/isHighSurrogate (.charAt title (dec end))) (dec end) end)) "…"))))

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
  "The rows of the whole table: the focus first, then the week."
  [{:keys [today focus] :as selected}]
  (into (vec (map-indexed (fn [index {:keys [title day]}]
                            [(str "Focus " (inc index)) (fitted title) (calendar/shown today day)])
                          focus))
        (week-rows selected (- most-rows (count focus)))))

(defn- counted
  "A number with its noun, in the plural unless it is one."
  [number noun]
  (str number " " noun (when (not= 1 number) "s")))

(defn card
  "The Pulse card for a selection, as Conduit's own card checker takes it."
  [title {:keys [today week-end focus deadlines] :as selected}]
  {:title title
   :why "The Todoist tasks picked as today's focus, and the deadlines ending this week."
   :entry {:line (str "Todoist: " (counted (count focus) "focus task") ", "
                      (counted (count deadlines) "deadline") " this week")
           :detail (str "Deadlines through " (calendar/shown today week-end) ".")
           :shape "drawn"
           :facts {:body {:type "table"
                          :title title
                          :table {:columns ["Group" "Task" "Deadline"] :rows (rows selected)}}}
           :actions []
           :subject subject}})

(defn- listed
  "Tasks as lines of a list, each with its day."
  [today mark tasks]
  (map-indexed (fn [index {:keys [title day]}] (str (mark index) title " (" (calendar/shown today day) ")")) tasks))

(defn text
  "The selection in words, for a written brief."
  [{:keys [today focus deadlines] :as selected}]
  (str/join "\n" (concat ["**Focus**"]
                         (or (seq (listed today #(str (inc %) ". ") focus)) ["- No task picked"])
                         ["" "**Deadlines this week**"]
                         (or (seq (listed today (constantly "- ") deadlines))
                             [(str "- " (none-this-week selected))]))))
