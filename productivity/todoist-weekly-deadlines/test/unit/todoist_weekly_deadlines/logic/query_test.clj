(ns todoist-weekly-deadlines.logic.query-test
  (:require [clojure.test :refer [deftest is]]
            [todoist-weekly-deadlines.logic.query :as query])
  (:import [java.time LocalDate]))

(def settings {:week-ends-on :sunday :focus {:days-ahead 14} :deadline-marker "**Hard deadline:"
               :todoist {:server "tasks" :filters ["p1" "@garden"]}})

(def today (LocalDate/parse "2026-12-31"))

(defn- filters
  "The filters asked for on an account."
  [deadlines-in]
  (keep #(get-in % [:arguments :filter]) (query/queries settings {:deadlines-in deadlines-in} today)))

(defn- days-read
  "How many days ahead are read with a focus horizon."
  [days-ahead]
  (get-in (first (query/queries (assoc-in settings [:focus :days-ahead] days-ahead) {:deadlines-in :description} today))
          [:arguments :daysCount]))

(deftest the-account-is-asked-first
  (is (= {:server "tasks" :tool "user-info" :arguments {}} (query/account-query settings))))

(deftest a-free-account-is-searched-for-deadlines-in-descriptions
  (is (= [{:tool "find-tasks-by-date"
           :arguments {:startDate "2026-12-31" :daysCount 15 :overdueOption "exclude-overdue" :limit 100}}
          {:tool "find-tasks" :arguments {:filter "overdue" :limit 100}}
          {:tool "find-tasks" :arguments {:filter "search: Hard deadline" :limit 100}}
          {:tool "find-tasks" :arguments {:filter "p1" :limit 100}}
          {:tool "find-tasks" :arguments {:filter "@garden" :limit 100}}]
         (query/queries settings {:deadlines-in :description} today))))

(deftest a-paid-account-is-also-asked-for-its-deadline-field
  (is (= ["overdue" "search: Hard deadline" "deadline before: 2027-01-15" "p1" "@garden"] (filters :field))))

(deftest the-days-read-always-reach-the-end-of-the-week
  (is (= 4 (days-read 0) (days-read 3)))
  (is (= 5 (days-read 4))))

(deftest a-marker-is-searched-by-its-words-only
  (is (= "Prazo final 1" (query/marker-words "**Prazo (final) & 1:")))
  (is (= "" (query/marker-words "**:"))))

(deftest a-cut-task-is-fetched-whole
  (is (= [{:tool "fetch-object" :arguments {:type "task" :id "a1"}}] (query/whole-task-queries ["a1"]))))
