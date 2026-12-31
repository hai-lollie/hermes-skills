(ns todoist-weekly-deadlines.logic.week-test
  (:require [clojure.test :refer [deftest is]]
            [todoist-weekly-deadlines.logic.week :as week]
            [todoist-weekly-deadlines.tasks :refer [ids task today]])
  (:import [java.time LocalDate]))

(def week-end (LocalDate/parse "2027-01-03"))

(deftest the-weeks-deadlines-run-from-today-to-its-last-day
  (is (= ["today" "last"]
         (ids (week/deadlines today week-end
                              [(task "late" "2026-12-30") (task "last" "2027-01-03") (task "next" "2027-01-04")
                               (task "none" nil) (task "today" "2026-12-31")])))))

(deftest deadlines-go-by-day-then-priority-then-title
  (is (= ["d" "a" "b" "c"]
         (ids (week/deadlines today week-end
                              [(task "c" "2027-01-02" :priority nil) (task "b" "2027-01-02" :priority "p1")
                               (task "a" "2027-01-02" :priority "p1") (task "d" "2027-01-01" :priority "p4")])))))
