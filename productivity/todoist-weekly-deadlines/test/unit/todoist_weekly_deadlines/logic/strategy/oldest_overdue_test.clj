(ns todoist-weekly-deadlines.logic.strategy.oldest-overdue-test
  (:require [clojure.test :refer [deftest is]]
            [todoist-weekly-deadlines.logic.strategy.oldest-overdue :as oldest-overdue]
            [todoist-weekly-deadlines.tasks :refer [ids task today]]))

(deftest what-waits-longest-comes-first
  (is (= ["old" "b" "a"]
         (ids (oldest-overdue/candidates
               {:today today
                :tasks [(task "a" "2026-12-30") (task "today" "2026-12-31") (task "b" "2026-12-30" :priority "p1")
                        (task "none" nil) (task "old" "2026-09-01" :priority "p4")]})))))
