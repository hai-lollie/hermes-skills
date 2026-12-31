(ns todoist-weekly-deadlines.logic.strategy.quiet-area-test
  (:require [clojure.test :refer [deftest is testing]]
            [todoist-weekly-deadlines.logic.strategy.quiet-area :as quiet-area]
            [todoist-weekly-deadlines.tasks :refer [ids task today]]))

(deftest the-area-where-nothing-was-finished-for-longest-comes-first
  (is (= ["never" "quiet" "busy"]
         (ids (quiet-area/candidates
               {:today today
                :finished [{:project "garden" :section "beds" :finished-at "2026-12-30T10:00:00Z"}
                           {:project "garden" :section "beds" :finished-at "2026-11-01T10:00:00Z"}
                           {:project "kitchen" :finished-at "2026-12-01T10:00:00Z"}]
                :tasks [(task "busy" nil :project "garden" :section "beds" :priority "p1")
                        (task "quiet" nil :project "kitchen" :priority "p1")
                        (task "never" nil :project "garden" :section "pond")]}))))
  (testing "in one area by priority, then by day"
    (is (= ["b" "near" "a"]
           (ids (quiet-area/candidates
                 {:today today
                  :finished []
                  :tasks [(task "a" nil) (task "near" "2027-01-01") (task "b" nil :priority "p1")]}))))))
