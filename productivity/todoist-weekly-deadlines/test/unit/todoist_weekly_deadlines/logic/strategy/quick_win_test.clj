(ns todoist-weekly-deadlines.logic.strategy.quick-win-test
  (:require [clojure.test :refer [deftest is]]
            [todoist-weekly-deadlines.logic.strategy.quick-win :as quick-win]
            [todoist-weekly-deadlines.tasks :refer [ids task today]]))

(def settings {:quick-win {:most-minutes 30 :labels ["quick"]}})

(deftest short-and-labelled-tasks-are-quick
  (is (= ["short" "labelled" "limit"]
         (ids (quick-win/candidates
               {:today today
                :settings settings
                :tasks [(task "limit" nil :minutes 30 :title "Z") (task "long" nil :minutes 31) (task "unknown" nil)
                        (task "labelled" nil :labels ["home" "quick"] :title "A") (task "short" nil :minutes 5)]})))))

(deftest importance-comes-before-length
  (is (= ["b" "a"]
         (ids (quick-win/candidates
               {:today today
                :settings settings
                :tasks [(task "a" nil :minutes 5) (task "b" nil :minutes 25 :priority "p1")]})))))
