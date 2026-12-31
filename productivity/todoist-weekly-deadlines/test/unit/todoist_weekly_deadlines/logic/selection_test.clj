(ns todoist-weekly-deadlines.logic.selection-test
  (:require [clojure.test :refer [deftest is testing]]
            [todoist-weekly-deadlines.logic.selection :as selection])
  (:import [java.time LocalDate]))

(def today (LocalDate/parse "2026-12-31"))

(def week-end (LocalDate/parse "2027-01-03"))

(defn- task
  "A task due on a day, or on none."
  ([id day] (task id day "p2"))
  ([id day priority] {:id id :title (str "Task " id) :day (some-> day LocalDate/parse) :priority priority :labels []}))

(deftest the-weeks-deadlines-run-from-today-to-its-last-day
  (is (= ["today" "last"]
         (map :id (selection/deadlines today week-end
                                       [(task "late" "2026-12-30") (task "last" "2027-01-03") (task "next" "2027-01-04")
                                        (task "none" nil) (task "today" "2026-12-31")])))))

(deftest deadlines-go-by-day-then-priority-then-title
  (is (= ["d" "a" "b" "c"]
         (map :id (selection/deadlines today week-end
                                       [(task "c" "2027-01-02" nil) (task "b" "2027-01-02" "p1")
                                        (task "a" "2027-01-02" "p1") (task "d" "2027-01-01" "p4")])))
      "a and b tie on day and priority, so the title decides"))

(deftest the-most-pressing-tasks-are-offered-first
  (is (= {:offered ["soon" "late" "far" "undated"] :left-out 1}
         (update (selection/offer today 4 [(task "low" "2026-12-31" "p4") (task "undated" nil "p1")
                                           (task "far" "2027-01-20" "p1") (task "late" "2026-12-28" "p1")
                                           (task "soon" "2027-01-01" "p1")])
                 :offered #(map :id %))))
  (is (= 0 (:left-out (selection/offer today 1 [(task "a" nil)])))))

(def tasks [(task "a" nil) (task "b" nil) (task "c" nil) (task "d" nil)])

(deftest the-focus-keeps-the-order-it-was-picked-in
  (is (= {:focus ["c" "a"]} (update (selection/focus 3 tasks #{} ["c" "a"]) :focus #(map :id %))))
  (is (= 3 (count (:focus (selection/focus 3 tasks #{} ["a" "b" "c"])))))
  (testing "nothing to pick from"
    (is (= {:focus []} (selection/focus 3 [] #{} [])))))

(deftest a-focus-outside-the-limits-is-refused
  (is (= {:refused :too-many-focus-tasks :max 3} (selection/focus 3 tasks #{} ["a" "b" "c" "d"])))
  (is (= {:refused :repeated-focus-task} (selection/focus 3 tasks #{} ["a" "a"])))
  (is (= {:refused :excluded-focus-task :ids ["w"]} (selection/focus 3 tasks #{"w"} ["a" "w"])))
  (is (= {:refused :unknown-focus-task :ids ["x"]} (selection/focus 3 tasks #{"w"} ["x" "a"])))
  (is (= {:refused :no-focus-task} (selection/focus 3 tasks #{} []))))
