(ns todoist-weekly-deadlines.logic.card-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [todoist-weekly-deadlines.logic.card :as card]
            [todoist-weekly-deadlines.tasks :refer [task today]])
  (:import [java.time LocalDate]))

(def chosen {:today today :week-end (LocalDate/parse "2027-01-03")
             :top [(task "1" "2027-01-12" :title "Water the ferns" :strategy :nearest-deadline)
                   (task "2" "2026-12-07" :title "Return the book" :strategy :random)]
             :deadlines [(task "3" "2027-01-02" :title "Send the form")]})

(deftest the-card-lists-the-top-tasks-and-right-after-them-the-week
  (is (= {:title "My week"
          :why "Today's top Todoist tasks, then every deadline that ends this week."
          :entry {:line "Todoist: top 2 and 1 deadline this week"
                  :detail "Deadlines through Sun 3 Jan."
                  :shape "drawn"
                  :facts {:body {:type "table"
                                 :title "My week"
                                 :table {:columns ["Group" "Task" "Deadline"]
                                         :rows [["Top 1" "Water the ferns" "Tue 12 Jan"]
                                                ["Top 2" "Return the book" "Overdue 7 Dec 2026"]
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
  (is (= "Todoist: top 0 and 0 deadlines this week"
         (get-in (card/card "Week" (assoc chosen :top [] :deadlines [])) [:entry :line]))))

(deftest a-card-never-holds-more-rows-than-can-be-drawn
  (let [many (fn [n] (rows (assoc chosen :deadlines (repeat n (task "a" "2027-01-01" :title "Due")))))]
    (is (= ["This week" "Due" "Fri 1 Jan"] (last (many 48))))
    (is (= 50 (count (many 48)) (count (many 49)) (count (many 200))))
    (testing "and tells how many it leaves out"
      (is (= ["This week" "+2 more in Todoist" "–"] (last (many 49))))
      (is (= ["This week" "+153 more in Todoist" "–"] (last (many 200)))))))

(deftest a-long-title-is-cut-to-fit-its-cell
  (let [letters (fn [n] (str/join (repeat n "a")))
        title-of (fn [title] (second (first (rows (assoc chosen :top [(task "a" nil :title title)])))))]
    (is (= (letters 80) (title-of (letters 80))))
    (is (= (str (letters 79) "…") (title-of (letters 81))))
    (testing "counted in characters, so that an emoji is one and is never split"
      (is (= (str (letters 78) "🎀🎀") (title-of (str (letters 78) "🎀🎀"))))
      (is (= (str (letters 78) "🎀…") (title-of (str (letters 78) "🎀🎀🎀")))))))

(deftest the-text-says-what-the-card-says-and-why-a-task-is-there
  (is (= (str "**Top 2**\n1. Water the ferns (Tue 12 Jan, nearest deadline)\n"
              "2. Return the book (Overdue 7 Dec 2026, random)\n\n"
              "**Deadlines this week**\n- Send the form (Sat 2 Jan)")
         (card/text chosen)))
  (is (= (str "**Top tasks**\n- The strategies found no task\n\n"
              "**Deadlines this week**\n- No deadlines through Sun 3 Jan")
         (card/text (assoc chosen :top [] :deadlines [])))))

(deftest the-inbox-report-holds-the-text-once-a-day-and-content
  (let [report (card/report "My week" chosen)
        id-of (fn [title task-title] (:id (card/report title (assoc-in chosen [:top 0 :title] task-title))))]
    (is (= {:title "My week" :body (card/text chosen)} (select-keys report [:title :body])))
    (is (str/starts-with? (:id report) "todoist-week:2026-12-31:"))
    (is (= report (card/report "My week" chosen)))
    (is (distinct? (id-of "My week" "Aa") (id-of "My week" "BB") (id-of "Our week" "Aa")))
    (is (>= 128 (count (:id report))) "Conduit takes no longer id")))
