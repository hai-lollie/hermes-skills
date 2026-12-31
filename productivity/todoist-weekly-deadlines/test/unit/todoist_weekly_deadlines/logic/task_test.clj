(ns todoist-weekly-deadlines.logic.task-test
  (:require [clojure.test :refer [deftest is testing]]
            [todoist-weekly-deadlines.logic.task :as task])
  (:import [java.time LocalDate]))

(def settings {:deadline-marker "Hard deadline:" :excluded-labels ["someday" "waiting"]})

(def free {:deadlines-in :description :timezone "UTC"})

(def paid {:deadlines-in :field :timezone "UTC"})

(defn- raw
  "A task as Todoist answers it, with some fields changed."
  [& {:as fields}]
  (merge {:id "a1" :content "Send the form" :description "" :priority "p2" :labels []} fields))

(defn- cut
  "A task whose description Todoist cut short, with some fields changed."
  [& {:as fields}]
  (dissoc (merge (raw) {:descriptionPreview "Long…"} fields) :description))

(defn- day-in
  "The day the one task has on an account."
  [account & fields]
  (:day (first (:tasks (task/tasks settings account [(apply raw fields)])))))

(deftest a-task-keeps-what-the-card-needs
  (is (= [{:id "a1" :title "Send the form" :day (LocalDate/parse "2027-01-02") :priority "p2" :labels ["quick"]}]
         (:tasks (task/tasks settings free [(raw :dueDate "2027-01-02" :labels ["quick"])])))))

(deftest a-deadline-in-the-description-wins-over-the-due-date
  (is (= (LocalDate/parse "2027-01-02")
         (day-in free :dueDate "2027-01-09" :description "Notes.\n\n**Hard deadline: 2027-01-02.**")))
  (testing "in any letter case and spacing"
    (is (= (LocalDate/parse "2027-01-02") (day-in free :description "HARD DEADLINE:2027-01-02"))))
  (testing "the last one written counts"
    (is (= (LocalDate/parse "2027-01-05")
           (day-in free :description "Hard deadline: 2027-01-02\nHard deadline: 2027-01-05")))))

(deftest on-a-paid-plan-the-deadline-field-comes-first
  (let [fields [:deadlineDate "2027-01-01" :description "Hard deadline: 2027-01-02" :dueDate "2027-01-09"]]
    (is (= (LocalDate/parse "2027-01-01") (apply day-in paid fields)))
    (testing "a free account has no such field, so one left from before does not count"
      (is (= (LocalDate/parse "2027-01-02") (apply day-in free fields)))))
  (testing "a task from before the paid plan still has its line"
    (is (= (LocalDate/parse "2027-01-02")
           (day-in paid :description "Hard deadline: 2027-01-02" :dueDate "2027-01-09"))))
  (is (= (LocalDate/parse "2027-01-09") (day-in paid :dueDate "2027-01-09"))))

(deftest a-date-that-cannot-be-read-is-told-and-never-guessed
  (doseq [[account fields] [[free {:description "Hard deadline: 2027-02-30" :dueDate "2027-01-09"}]
                            [free {:description "Hard deadline: soon" :dueDate "2027-01-09"}]
                            [paid {:deadlineDate "soon" :dueDate "2027-01-09"}]]]
    (let [{[found] :tasks :keys [unreadable]} (task/tasks settings account [(merge (raw) fields)])]
      (is (= (LocalDate/parse "2027-01-09") (:day found)) (str fields))
      (is (= ["a1"] unreadable) (str fields))))
  (let [{[found] :tasks :keys [unreadable]} (task/tasks settings free [(raw :dueDate "whenever")])]
    (is (nil? (:day found)))
    (is (= ["a1"] unreadable)))
  (is (= [] (:unreadable (task/tasks settings free [(raw)])))))

(deftest tasks-with-an-excluded-label-stay-out
  (let [{:keys [tasks excluded]} (task/tasks settings free [(raw :labels ["quick" "waiting"])
                                                            (raw :id "a2" :labels ["quick"])])]
    (is (= ["a2"] (map :id tasks)))
    (is (= #{"a1"} excluded))))

(deftest a-task-found-twice-is-one-task
  (is (= ["a1" "a2"] (sort (map :id (:tasks (task/tasks settings free [(raw) (raw :id "a2") (raw)]))))))
  (testing "a copy with its whole description beats a cut one, in either order"
    (let [whole (raw :description "Hard deadline: 2027-01-02")]
      (doseq [answers [[(cut) whole] [whole (cut)]]]
        (is (= [(LocalDate/parse "2027-01-02")] (map :day (:tasks (task/tasks settings free answers)))))
        (is (= [] (task/unread settings free answers)))))))

(deftest a-cut-description-has-to-be-read-in-full-first
  (is (= ["a1"] (task/unread settings free [(cut) (cut)])))
  (is (= ["a1"] (task/unread settings paid [(cut)])))
  (testing "not when the deadline field already tells"
    (is (= [] (task/unread settings paid [(cut :deadlineDate "2027-01-01")])))
    (is (= ["a1"] (task/unread settings free [(cut :deadlineDate "2027-01-01")]))))
  (testing "nor for a task that stays out, or one that simply has no description"
    (is (= [] (task/unread settings free [(cut :labels ["waiting"])])))
    (is (= [] (task/unread settings free [(dissoc (raw) :description)])))))

(deftest a-title-is-one-plain-line
  (let [title (fn [content] (:title (first (:tasks (task/tasks settings free [(raw :content content)])))))]
    (is (= "Read the guide now" (title "Read  [the guide](https://example.com/a)\nnow")))
    (is (= "Untitled task" (title " ")))))

(deftest only-whole-tasks-are-accepted
  (is (task/readable? [(raw) (dissoc (raw) :labels :description)]))
  (doseq [broken [nil {} "tasks" ["text"] [(raw :id nil)] [(raw :id " ")] [(raw :content nil)]
                  [(raw) (raw :labels "waiting")] [(raw :labels [1])] [(raw :description 5)]]]
    (is (not (task/readable? broken)) (pr-str broken))))
