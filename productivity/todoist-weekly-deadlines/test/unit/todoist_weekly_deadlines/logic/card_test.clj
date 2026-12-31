(ns todoist-weekly-deadlines.logic.card-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [todoist-weekly-deadlines.logic.card :as card])
  (:import [java.time LocalDate]))

(def today (LocalDate/parse "2026-12-31"))

(def week-end (LocalDate/parse "2027-01-03"))

(defn- task
  "A task due on a day, or on none."
  [title day]
  {:id title :title title :day (some-> day LocalDate/parse)})

(def chosen {:today today :week-end week-end
             :focus [(task "Water the ferns" "2027-01-12") (task "Return the book" "2026-12-07")]
             :deadlines [(task "Send the form" "2027-01-02")]})

(deftest the-card-lists-the-focus-and-then-the-week
  (is (= {:title "My week"
          :why "The Todoist tasks picked as today's focus, and the deadlines ending this week."
          :entry {:line "Todoist: 2 focus tasks, 1 deadline this week"
                  :detail "Deadlines through Sun 3 Jan."
                  :shape "drawn"
                  :facts {:body {:type "table"
                                 :title "My week"
                                 :table {:columns ["Group" "Task" "Deadline"]
                                         :rows [["Focus 1" "Water the ferns" "Tue 12 Jan"]
                                                ["Focus 2" "Return the book" "Overdue 7 Dec 2026"]
                                                ["This week" "Send the form" "Sat 2 Jan"]]}}}
                  :actions []
                  :subject "todoist:focus-and-week-deadlines"}}
         (card/card "My week" chosen))))

(defn- rows
  "The table rows of a card."
  [selected]
  (get-in (card/card "Week" selected) [:entry :facts :body :table :rows]))

(deftest a-week-without-deadlines-says-so
  (is (= ["This week" "No deadlines through Sun 3 Jan" "–"] (last (rows (assoc chosen :deadlines [])))))
  (is (= "Todoist: 0 focus tasks, 0 deadlines this week"
         (get-in (card/card "Week" (assoc chosen :focus [] :deadlines [])) [:entry :line]))))

(deftest a-card-never-holds-more-rows-than-can-be-drawn
  (let [many (fn [n] (rows (assoc chosen :deadlines (repeat n (task "Due" "2027-01-01")))))]
    (is (= ["This week" "Due" "Fri 1 Jan"] (last (many 48))))
    (is (= 50 (count (many 48)) (count (many 49)) (count (many 200))))
    (testing "and tells how many it leaves out"
      (is (= ["This week" "+2 more in Todoist" "–"] (last (many 49))))
      (is (= ["This week" "+153 more in Todoist" "–"] (last (many 200)))))))

(deftest a-long-title-is-cut-to-fit-its-cell
  (let [letters (fn [n] (str/join (repeat n "a")))
        title-of (fn [title] (second (first (rows (assoc chosen :focus [(task title nil)])))))]
    (is (= (letters 80) (title-of (letters 80))))
    (is (= (str (letters 79) "…") (title-of (letters 81))))
    (testing "without splitting an emoji in two"
      (is (= (str (letters 78) "…") (title-of (str (letters 78) "🎀aa"))))
      (is (= (str (letters 77) "🎀…") (title-of (str (letters 77) "🎀🎀🎀")))))))

(deftest the-text-says-what-the-card-says
  (is (= (str "**Focus**\n1. Water the ferns (Tue 12 Jan)\n2. Return the book (Overdue 7 Dec 2026)\n\n"
              "**Deadlines this week**\n- Send the form (Sat 2 Jan)")
         (card/text chosen)))
  (is (= "**Focus**\n- No task picked\n\n**Deadlines this week**\n- No deadlines through Sun 3 Jan"
         (card/text (assoc chosen :focus [] :deadlines [])))))
