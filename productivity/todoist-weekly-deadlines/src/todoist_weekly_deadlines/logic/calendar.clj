(ns todoist-weekly-deadlines.logic.calendar
  (:import [java.time DateTimeException DayOfWeek LocalDate LocalDateTime OffsetDateTime ZoneId]
           [java.time.format DateTimeFormatter]
           [java.time.temporal TemporalAdjusters]
           [java.util Locale]))

(def weekdays
  "The days a week can end on, by name."
  (zipmap [:monday :tuesday :wednesday :thursday :friday :saturday :sunday] (DayOfWeek/values)))

(defn week-end
  "The last day of the week that today belongs to."
  [^LocalDate today weekday]
  (.with today (TemporalAdjusters/nextOrSame (weekdays weekday))))

(defn time-zone?
  "Tell whether a value names a time zone, such as Europe/Lisbon."
  [value]
  (try
    (boolean (and (string? value) (ZoneId/of value)))
    (catch DateTimeException _ false)))

(defn- day-written
  "The day a reader finds in the text, or nil."
  [reader text]
  (try
    (reader text)
    (catch DateTimeException _ nil)))

(defn day-of
  "The calendar day a Todoist date names in a time zone, or nil when it names none."
  [timezone text]
  (when (string? text)
    (some #(day-written % text)
          [#(LocalDate/parse %)
           #(.toLocalDate (LocalDateTime/parse %))
           #(.toLocalDate (.atZoneSameInstant (OffsetDateTime/parse %) (ZoneId/of timezone)))])))

(defn- written
  "A day in a date pattern, in English on every system."
  [^LocalDate day pattern]
  (.format day (DateTimeFormatter/ofPattern pattern Locale/ENGLISH)))

(defn shown
  "How a day reads on the card, seen from today."
  [^LocalDate today ^LocalDate day]
  (cond
    (nil? day) "No date"
    (.isBefore day today) (str "Overdue " (written day "d MMM yyyy"))
    (.isAfter day (.plusMonths today 6)) (written day "EEE d MMM yyyy")
    :else (written day "EEE d MMM")))
