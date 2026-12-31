(ns todoist-weekly-deadlines.logic.query-test
  (:require [clojure.test :refer [deftest is]]
            [todoist-weekly-deadlines.logic.query :as query]
            [todoist-weekly-deadlines.tasks :refer [today]]))

(deftest the-account-is-asked-first
  (is (= {:server "tasks" :tool "user-info" :arguments {}} (query/account-query {:todoist {:server "tasks"}}))))

(deftest every-open-task-is-read-without-any-filter
  (is (= {:tool "find-tasks" :arguments {:limit 100}} query/open-tasks)))

(deftest finished-tasks-are-read-for-three-months
  (is (= {:tool "find-completed-tasks"
          :arguments {:getBy "completion" :since "2026-10-02" :until "2026-12-31" :limit 200}}
         (query/finished-tasks today))))

(deftest a-cut-task-is-fetched-whole
  (is (= [{:tool "fetch-object" :arguments {:type "task" :id "a1"}}] (query/whole-task-queries ["a1"]))))
