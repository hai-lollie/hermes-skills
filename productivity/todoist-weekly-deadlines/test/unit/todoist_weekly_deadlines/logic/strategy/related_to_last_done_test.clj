(ns todoist-weekly-deadlines.logic.strategy.related-to-last-done-test
  (:require [clojure.test :refer [deftest is testing]]
            [todoist-weekly-deadlines.logic.strategy.related-to-last-done :as related-to-last-done]
            [todoist-weekly-deadlines.tasks :refer [ids task today]]))

(def done
  [{:id "older" :project "other" :labels [] :finished-at "2026-12-01T10:00:00Z"}
   {:id "last" :project "garden" :section "beds" :parent "spring" :labels ["outside"]
    :finished-at "2026-12-30T10:00:00Z"}])

(deftest the-closest-to-the-last-finished-task-comes-first
  (is (= ["sibling" "section" "label" "project"]
         (ids (related-to-last-done/candidates
               {:today today
                :finished (shuffle done)
                :tasks [(task "project" nil :project "garden" :labels ["dry"])
                        (task "stranger" nil :project "other" :priority "p1")
                        (task "label" nil :project "garden" :labels ["outside"])
                        (task "section" nil :project "garden" :section "beds")
                        (task "sibling" nil :project "garden" :section "beds" :parent "spring")]})))))

(deftest equally-close-tasks-go-by-priority-and-then-by-day
  (is (= ["b" "near" "a"]
         (ids (related-to-last-done/candidates
               {:today today
                :finished done
                :tasks [(task "a" nil :project "garden") (task "b" nil :project "garden" :priority "p1")
                        (task "near" "2027-01-01" :project "garden")]})))))

(deftest what-is-at-hand-counts-instead-of-the-last-finished-one
  (is (= ["stranger"]
         (ids (related-to-last-done/candidates
               {:today today
                :finished done
                :current (task "now" nil :project "other")
                :tasks [(task "now" nil :project "other") (task "stranger" nil :project "other")
                        (task "project" nil :project "garden")]}))))
  (testing "tasks without any place are not alike for that"
    (is (= [] (ids (related-to-last-done/candidates
                    {:today today :finished [] :current (task "now" nil) :tasks [(task "a" nil)]}))))))

(deftest with-nothing-finished-nothing-is-related
  (is (= [] (ids (related-to-last-done/candidates {:today today :finished [] :tasks [(task "a" nil :project "p")]})))))
