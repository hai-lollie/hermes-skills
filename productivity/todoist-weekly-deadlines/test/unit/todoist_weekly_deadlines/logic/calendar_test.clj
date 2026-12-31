(ns todoist-weekly-deadlines.logic.calendar-test
  (:require [clojure.test :refer [deftest is testing]]
            [todoist-weekly-deadlines.logic.calendar :as calendar])
  (:import [java.time LocalDate]))

(def thursday (LocalDate/parse "2026-12-31"))

(deftest the-week-ends-on-the-chosen-day
  (is (= (LocalDate/parse "2027-01-03") (calendar/week-end thursday :sunday)))
  (is (= (LocalDate/parse "2027-01-01") (calendar/week-end thursday :friday)))
  (testing "a week that ends today is not over yet"
    (is (= thursday (calendar/week-end thursday :thursday)))))

(deftest a-date-names-a-day-in-the-users-zone
  (is (= thursday (calendar/day-of "America/Halifax" "2026-12-31")))
  (is (= thursday (calendar/day-of "America/Halifax" "2026-12-31T23:30:00")))
  (testing "an instant after midnight in UTC is still the evening before in the west"
    (is (= thursday (calendar/day-of "America/Halifax" "2027-01-01T01:30:00Z"))))
  (testing "text that names no real day"
    (is (nil? (calendar/day-of "UTC" "2027-02-30")))
    (is (nil? (calendar/day-of "UTC" "someday")))
    (is (nil? (calendar/day-of "UTC" "2027-01-020")))))

(deftest a-written-deadline-is-exactly-one-day
  (is (= thursday (calendar/day-named "2026-12-31")))
  (is (= [nil nil nil] (map calendar/day-named ["2026-12-31T10:00" "2026-12-32" ""]))))

(deftest a-day-is-shown-by-how-it-relates-to-today
  (is (= "Thu 31 Dec" (calendar/shown thursday thursday)))
  (is (= "Tue 12 Jan" (calendar/shown thursday (LocalDate/parse "2027-01-12"))))
  (is (= "Overdue 30 Dec 2026" (calendar/shown thursday (LocalDate/parse "2026-12-30"))))
  (is (= "No date" (calendar/shown thursday nil)))
  (testing "a day over half a year away carries its year"
    (is (= "Wed 30 Jun" (calendar/shown thursday (LocalDate/parse "2027-06-30"))))
    (is (= "Thu 1 Jul 2027" (calendar/shown thursday (LocalDate/parse "2027-07-01"))))))
