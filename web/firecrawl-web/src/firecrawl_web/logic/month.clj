(ns firecrawl-web.logic.month
  (:import [java.time Instant YearMonth ZoneId]
           [java.time.format DateTimeParseException]
           [java.time.temporal ChronoUnit]))

(defn bounds
  "The first moment of a user's month around an instant, and of the next, as UTC text."
  [time-zone ^Instant instant]
  (let [first-day (-> (.atZone instant (ZoneId/of time-zone)) .toLocalDate (.withDayOfMonth 1))]
    (mapv #(str (.toInstant (.atStartOfDay (.plusMonths first-day %) (ZoneId/of time-zone)))) [0 1])))

(defn starting
  "The first moment of a month named like 2026-03 in a user's zone; nil when it names none."
  [time-zone month-name]
  (try
    (some-> month-name YearMonth/parse (.atDay 1) (.atStartOfDay (ZoneId/of time-zone)) .toInstant)
    (catch DateTimeParseException _ nil)))

(defn named
  "The month of an instant in a user's zone, such as 2026-03."
  [time-zone ^Instant instant]
  (str (YearMonth/from (.atZone instant (ZoneId/of time-zone)))))

(defn moment
  "An instant as UTC text in whole seconds, so that texts sort like the moments they name."
  [^Instant instant]
  (str (.truncatedTo instant ChronoUnit/SECONDS)))
