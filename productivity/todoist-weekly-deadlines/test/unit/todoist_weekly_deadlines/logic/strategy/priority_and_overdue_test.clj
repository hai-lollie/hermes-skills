(ns todoist-weekly-deadlines.logic.strategy.priority-and-overdue-test
  (:require [clojure.test :refer [deftest is]]
            [todoist-weekly-deadlines.logic.strategy.priority-and-overdue :as priority-and-overdue]
            [todoist-weekly-deadlines.tasks :refer [ids task today]]))

(deftest among-overdue-tasks-the-important-and-most-recent-come-first
  (is (= ["recent" "old" "low"]
         (ids (priority-and-overdue/candidates
               {:today today
                :tasks [(task "low" "2026-12-30") (task "old" "2026-09-01" :priority "p1")
                        (task "recent" "2026-12-20" :priority "p1") (task "today" "2026-12-31" :priority "p1")
                        (task "none" nil :priority "p1")]})))))
