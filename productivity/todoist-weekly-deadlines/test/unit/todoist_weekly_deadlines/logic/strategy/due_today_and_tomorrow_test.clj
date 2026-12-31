(ns todoist-weekly-deadlines.logic.strategy.due-today-and-tomorrow-test
  (:require [clojure.test :refer [deftest is]]
            [todoist-weekly-deadlines.logic.strategy.due-today-and-tomorrow :as due-today-and-tomorrow]
            [todoist-weekly-deadlines.tasks :refer [ids task today]]))

(deftest only-today-and-tomorrow-count
  (is (= ["today" "b" "a"]
         (ids (due-today-and-tomorrow/candidates
               {:today today
                :tasks [(task "a" "2027-01-01") (task "b" "2027-01-01" :priority "p1") (task "later" "2027-01-02")
                        (task "late" "2026-12-30") (task "none" nil) (task "today" "2026-12-31")]})))))
