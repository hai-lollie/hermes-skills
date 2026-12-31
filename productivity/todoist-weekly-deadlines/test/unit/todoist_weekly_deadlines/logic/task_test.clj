(ns todoist-weekly-deadlines.logic.task-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [todoist-weekly-deadlines.logic.task :as task])
  (:import [java.time LocalDate]))

(def settings {:deadline-marker "Hard deadline:" :excluded-labels ["someday" "waiting"] :excluded-projects ["tour"]})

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
  (some-> (task/tasks settings account [(apply raw fields)]) :tasks first :day str))

(deftest what-the-card-and-the-strategies-need-is-kept
  (is (= [{:id "a1" :title "Send the form" :day (LocalDate/parse "2027-01-02") :priority "p2" :labels ["quick"]
           :project "p" :section "s" :parent "up" :minutes 90}]
         (:tasks (task/tasks settings free [(raw :dueDate "2027-01-02" :labels ["quick"] :projectId "p" :sectionId "s"
                                                 :parentId "up" :duration "1h30m")])))))

(deftest a-duration-is-counted-in-minutes
  (let [minutes (fn [duration] (:minutes (first (:tasks (task/tasks settings free [(raw :duration duration)])))))]
    (is (= [15 120 150 1440] (map minutes ["15m" "2h" "2h30m" "1d"])))
    (is (= [nil nil nil] (map minutes [nil "" "a while"])))
    (is (= [9999 nil nil nil nil] (map minutes ["9999m" "10000m" "00001h" "1h00001m" "9223372036854775807d"]))
        "four digits are enough for any task")))

(deftest a-deadline-in-the-description-wins-over-the-due-date
  (doseq [description ["Notes.\n\n**Hard deadline: 2027-01-02.**" "HARD DEADLINE:2027-01-02"
                       "**Hard deadline:** 2027-01-02"
                       "Hard deadline:\u00a02027-01-02, then rest" "(Hard deadline: 2027-01-02)"
                       "Hard deadline: 2027-01-05\nHard deadline: 2027-01-02"
                       "Hard deadline:\nHard deadline: 2027-01-02"
                       "Hard deadline: 2027-01-05;Hard deadline: 2027-01-02!!"
                       "Hard deadline:Hard deadline: 2027-01-02"]]
    (is (= "2027-01-02" (day-in free :dueDate "2027-01-09" :description description)) description)))

(deftest on-a-paid-plan-the-deadline-field-comes-first
  (let [fields [:deadlineDate "2027-01-01" :description "Hard deadline: 2027-01-02" :dueDate "2027-01-09"]]
    (is (= "2027-01-01" (apply day-in paid fields)))
    (testing "a free account has no such field, so one left from before does not count"
      (is (= "2027-01-02" (apply day-in free fields)))))
  (testing "a task with an empty field still has its line, or its due date"
    (doseq [nothing [nil "" " "]]
      (is (= "2027-01-02"
             (day-in paid :deadlineDate nothing :description "Hard deadline: 2027-01-02" :dueDate "2027-01-09")))
      (is (= "2027-01-09" (day-in paid :deadlineDate nothing :dueDate "2027-01-09"))))))

(deftest a-date-that-cannot-be-read-is-told-and-never-guessed
  (doseq [[account fields] [[free {:description "Hard deadline: 2027-02-30"}]
                            [free {:description "Hard deadline: soon"}]
                            [free {:description "Hard deadline:"}]
                            [free {:description "Hard deadline:\n\n2027-01-05 is when we met"}]
                            [free {:description "Hard deadline: 2027-01-020"}]
                            [free {:description (str "Hard deadline: 2027-01-02" (str/join (repeat 90 "!")) "or so")}]
                            [free {:description "Hard deadline: 2027-01-02T10:00"}]
                            [paid {:deadlineDate "soon"}]]]
    (let [answers [(merge (raw :dueDate "2027-01-09") fields)]
          {[found] :tasks :keys [unreadable]} (task/tasks settings account answers)]
      (is (= "2027-01-09" (str (:day found))) (str fields))
      (is (= ["a1"] unreadable) (str fields))))
  (let [{[found] :tasks :keys [unreadable]} (task/tasks settings free [(raw :dueDate "whenever")])]
    (is (nil? (:day found)))
    (is (= ["a1"] unreadable)))
  (is (= [] (:unreadable (task/tasks settings free [(raw)])))))

(deftest what-is-no-open-task-of-the-users-choice-stays-out
  (doseq [out [{:labels ["quick" "waiting"]} {:projectId "tour"} {:checked true} {:isUncompletable true}
               {:content "* A heading"}]]
    (is (= ["a2"] (map :id (:tasks (task/tasks settings free [(merge (raw) out) (raw :id "a2" :projectId "p")])))) out))
  (testing "also when only one of two copies says so"
    (doseq [copies [[(raw) (raw :labels ["waiting"])] [(raw :labels ["waiting"]) (raw)]]]
      (is (= [] (:tasks (task/tasks settings free copies)))))))

(deftest a-task-found-twice-is-one-task
  (is (= ["a1" "a2" "a3"]
         (map :id (:tasks (task/tasks settings free [(raw :id "a3") (raw) (raw :id "a2") (raw)]))))
      "in an order that does not depend on Todoist's")
  (testing "its newest copy counts, since a task may change while the pages are read"
    (let [on (fn [day] (raw :description (str "Hard deadline: " day)))
          day-of (fn [& answers] (str (:day (first (:tasks (task/tasks settings free answers))))))]
      (is (= "2027-01-02" (day-of (on "2027-01-05") (on "2027-01-02"))))
      (is (= "2027-01-05" (day-of (on "2027-01-02") (on "2027-01-05"))))
      (is (= "" (day-of (on "2027-01-02") (raw)))))))

(deftest a-cut-description-has-to-be-read-in-full-first
  (is (= ["a1"] (task/unread settings free [(raw) (cut)])))
  (is (= [] (task/unread settings free [(cut) (raw)])) "it may have been emptied before it was read in full")
  (is (= ["a1"] (task/unread settings free [(raw :descriptionPreview "Long…")])))
  (testing "not when the deadline field already tells"
    (is (= [] (task/unread settings paid [(cut :deadlineDate "2027-01-01")])))
    (is (= ["a1"] (task/unread settings paid [(cut :deadlineDate "")])))
    (is (= ["a1"] (task/unread settings free [(cut :deadlineDate "2027-01-01")]))))
  (testing "nor for a task that stays out, or one that simply has no description"
    (is (= [] (task/unread settings free [(cut :labels ["waiting"])])))
    (is (= [] (task/unread settings free [(dissoc (raw) :description)])))))

(deftest a-title-is-one-plain-line
  (let [title (fn [content] (:title (first (:tasks (task/tasks settings free [(raw :content content)])))))]
    (is (= "Read the guide now" (title "Read  [the guide](https://example.com/a)\nnow")))
    (is (= "Read Function (again) now" (title "Read [Function](https://example.com/F_(maths)_(a)) (again) now")))
    (is (= "a b" (title "a\u2028\u202eb")) "signs that turn or break a line go")
    (is (= "👩‍💻 🎀" (title "👩‍💻 🎀")))
    (is (= "Untitled task" (title " ") (title "\u200e") (title "\u200b\ufeff")))
    (is (= 500 (count (title (str/join (repeat 500 "["))))))))

(deftest finished-tasks-keep-their-place-and-time
  (is (= [{:id "a1" :project "p" :section "s" :parent nil :labels ["quick"] :finished-at "2026-12-30T10:00:00Z"}]
         (task/finished [(raw :projectId "p" :sectionId "s" :labels ["quick"] :completedAt "2026-12-30T10:00:00Z")
                         (raw :completedAt nil)]))))

(deftest a-current-task-is-named-by-id-or-words
  (let [tasks [{:id "a1" :title "Water the ferns"} {:id "a2" :title "Water the roses"} {:id "a3" :title "Roses"}]]
    (is (= "a1" (:id (task/named tasks "a1")) (:id (task/named tasks "FERNS"))))
    (is (= "a3" (:id (task/named tasks "roses"))) "the whole title beats a part of one")
    (is (nil? (task/named tasks "water")) "more than one")
    (is (nil? (task/named tasks "tulips")))))

(deftest only-whole-tasks-are-accepted
  (is (task/readable? [(raw) (dissoc (raw) :labels :description :priority)]))
  (doseq [broken [nil {} "tasks" ["text"] [(raw :id nil)] [(raw :id "a b")] [(raw :id "a,b")] [(raw :content nil)]
                  [(raw) (raw :labels "waiting")] [(raw :labels [1])] [(raw :description 5)] [(raw :priority 4)]
                  [(raw :priority "p5")] [(raw :dueDate 20270102)] [(raw :deadlineDate {})]
                  [(raw :descriptionPreview 1)] [(raw :projectId ["tour"])] [(raw :duration 15)]
                  [(raw :completedAt 1)] [(raw :checked "false")] [(raw :isUncompletable "no")]]]
    (is (not (task/readable? broken)) (pr-str broken))))
