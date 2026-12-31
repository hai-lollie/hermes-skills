(ns todoist-weekly-deadlines.logic.account-test
  (:require [clojure.test :refer [deftest is testing]]
            [todoist-weekly-deadlines.logic.account :as account]))

(deftest the-plan-decides-where-a-deadline-lives
  (doseq [[plan home] {"Todoist Free" :description "Todoist Pro" :field "Todoist Business" :field
                       "FREE" :description "pro" :field}]
    (is (= {:deadlines-in home :timezone "Asia/Tokyo"}
           (account/account {:timezone nil} {:plan plan :timezone "Asia/Tokyo" :email "user@example.com"}))
        plan)))

(deftest the-users-own-timezone-setting-wins
  (is (= "UTC" (:timezone (account/account {:timezone "UTC"} {:plan "Todoist Free" :timezone "Asia/Tokyo"}))))
  (is (= "UTC" (:timezone (account/account {:timezone "UTC"} {:plan "Todoist Free"})))))

(deftest an-account-that-cannot-be-read-is-refused
  (doseq [plan [nil "" "Todoist Prologue" "Todoist Galaxy" 5 "Free Pro"]]
    (is (= {:refused :unknown-plan} (account/account {:timezone "UTC"} {:plan plan})) (pr-str plan)))
  (doseq [zone [nil "" "Mars/Base" 5]]
    (is (= {:refused :unknown-timezone} (account/account {:timezone nil} {:plan "Todoist Free" :timezone zone}))
        (pr-str zone)))
  (testing "an answer that is no account at all"
    (is (= {:refused :unknown-plan} (account/account {:timezone "UTC"} ["Todoist Free"])))))

(deftest a-new-deadline-is-written-where-the-plan-can-keep-it
  (is (= "Add this line to the task description: Hard deadline: YYYY-MM-DD"
         (account/how-to-write {:deadlines-in :description} "Hard deadline:")))
  (is (= "Set the task's deadline field (deadlineDate)"
         (account/how-to-write {:deadlines-in :field} "Hard deadline:"))))
