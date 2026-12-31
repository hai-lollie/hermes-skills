(ns todoist-weekly-deadlines.logic.strategy.nearest-deadline-test
  (:require [clojure.test :refer [deftest is]]
            [todoist-weekly-deadlines.logic.strategy.nearest-deadline :as nearest-deadline]
            [todoist-weekly-deadlines.tasks :refer [ids task today]]))

(deftest the-next-days-are-looked-at-nearest-first
  (is (= ["today" "soon" "last"]
         (ids (nearest-deadline/candidates
               {:today today
                :settings {:top {:days-ahead 14}}
                :tasks [(task "late" "2026-12-30") (task "last" "2027-01-14") (task "beyond" "2027-01-15")
                        (task "none" nil) (task "soon" "2027-01-05") (task "today" "2026-12-31")]})))))

(deftest on-one-day-the-more-important-comes-first
  (is (= ["b" "a" "c"]
         (ids (nearest-deadline/candidates
               {:today today
                :settings {:top {:days-ahead 1}}
                :tasks [(task "c" "2027-01-01") (task "a" "2027-01-01") (task "b" "2027-01-01" :priority "p1")]})))))
