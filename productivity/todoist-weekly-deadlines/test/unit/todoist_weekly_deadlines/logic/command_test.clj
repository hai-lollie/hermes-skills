(ns todoist-weekly-deadlines.logic.command-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test :refer [match?]]
            [todoist-weekly-deadlines.logic.command :as command]
            [todoist-weekly-deadlines.plugin.strategies :as strategies])
  (:import [java.time Instant]))

(def settings {:timezone nil :week-ends-on :sunday :excluded-labels ["waiting"] :excluded-projects []
               :deadline-marker "Hard deadline:" :todoist {:server "todoist"}
               :top {:max 3 :days-ahead 14 :strategies [:nearest-deadline :oldest-overdue]}
               :quick-win {:labels ["quick"] :most-minutes 30}
               :card {:title "My week"} :inbox {:feed "Todoist"} :skill-steer "/home/user/steer.md"})

(def new-years-eve
  "Already 2027 in UTC."
  (Instant/parse "2027-01-01T02:00:00Z"))

(def free {:plan "Todoist Free" :timezone "America/Halifax"})

(def ferns {:id "ferns" :content "Water the ferns" :priority "p1" :dueDate "2027-01-12" :projectId "garden"})

(def form {:id "form" :content "Send the form" :priority "p2" :description "Hard deadline: 2027-01-02"})

(def book {:id "book" :content "Return the book" :priority "p3" :dueDate "2026-12-07" :projectId "town"})

(def parcel {:id "parcel" :content "Await the parcel" :priority "p1" :dueDate "2027-01-01" :labels ["waiting"]})

(def found {:account free :today "2026-12-31" :tasks [ferns form book parcel] :finished []})

(defn- answer
  "Run one command line on New Year's Eve."
  [command-line input]
  (command/answer settings strategies/all new-years-eve (command/request command-line) input))

(defn- top
  "The ids and strategies picked by a command line."
  [command-line input]
  (map (juxt :id :strategy) (:top (answer command-line input))))

(deftest a-command-line-is-one-command-with-its-choices
  (is (= {:command :card :strategies [:random :quick-win] :max 2 :current "Water, the ferns"}
         (command/request ["card" "--strategies=random, quick-win," "--max=2" "--current=Water, the ferns"])))
  (is (= {:command :card} (command/request ["card"])))
  (is (= {:command :card :strategies [:a]} (command/request ["card" "--strategies=a" "--current= "])))
  (is (= {:command :help} (command/request []) (command/request ["help"]) (command/request ["--help"])))
  (doseq [unknown [["publish"] ["check-config" "now"] ["card" "--max" "2"] ["card" "--max=two"] ["card" "--max=0"]
                   ["card" "--max=99999999999999999999"] ["card" "--strategies="] ["card" "--deliver=inbox"]
                   ["card" "--filter=p1"] ["account-query" "--max=2"]]]
    (is (= {:refused :unknown-command} (command/request unknown)) (pr-str unknown))))

(deftest the-account-decides-what-today-is
  (is (= {:today "2026-12-31" :calls [{:into "tasks" :tool "find-tasks" :arguments {:limit 100}}]}
         (answer ["queries"] {:account free})))
  (is (= "2027-01-01" (:today (answer ["queries"] {:account {:plan "Todoist Pro" :timezone "UTC"}})))))

(deftest finished-tasks-are-asked-for-only-when-a-strategy-needs-them-and-once
  (is (match? [{:into "tasks"} {:into "finished" :tool "find-completed-tasks" :arguments {:until "2026-12-31"}}]
              (:calls (answer ["queries" "--strategies=quiet-area,related-to-last-done,random"] {:account free})))))

(deftest the-top-tasks-come-from-the-configured-strategies-in-turn
  (is (= [["form" "nearest-deadline"] ["book" "oldest-overdue"] ["ferns" "nearest-deadline"]] (top ["card"] found))))

(deftest a-caller-may-choose-other-strategies-and-fewer-tasks
  (is (= [["book" "priority-and-overdue"]] (top ["card" "--strategies=priority-and-overdue"] found)))
  (is (= [["form" "nearest-deadline"]] (top ["card" "--max=1"] found)))
  (is (= [["stamps" "related-to-last-done"]]
         (top ["card" "--strategies=related-to-last-done" "--current=return the BOOK"]
              (update found :tasks conj {:id "stamps" :content "Buy stamps" :projectId "town"}))))
  (is (= {:refused :too-many-top-tasks :max 3}
         (answer ["card" "--max=4"] found)
         (answer ["queries" "--max=4"] {:account free}))
      "before any task is read")
  (is (= {:refused :unknown-strategy :strategies ["fortune"]}
         (answer ["card" "--strategies=random,fortune"] found)
         (answer ["queries" "--strategies=fortune"] {:account free})))
  (is (= {:refused :unknown-current-task} (answer ["card" "--current=the moon"] found))))

(deftest the-card-its-text-and-its-inbox-report-say-the-same
  (is (match? {:today "2026-12-31"
               :week-end "2027-01-03"
               :top [{:id "form" :title "Send the form" :when "Sat 2 Jan" :strategy "nearest-deadline"}]
               :deadlines [{:id "form" :title "Send the form" :when "Sat 2 Jan"}]
               :card {:title "My week"
                      :entry {:facts {:body {:table {:rows [["Top 1" "Send the form" "Sat 2 Jan"]
                                                            ["This week" "Send the form" "Sat 2 Jan"]]}}}}}
               :text #"(?s)^\*\*Top 1\*\*\n1\. Send the form.*Deadlines this week"
               :report {:feed "Todoist" :title "My week" :body #"Send the form"}
               :unreadable-dates []
               :new-deadlines "Add this line to the task description: Hard deadline: YYYY-MM-DD"
               :skill-steer "/home/user/steer.md"}
              (answer ["card" "--max=1"] found))))

(deftest unreadable-dates-are-told-by-title
  (let [undated (assoc found :tasks [(assoc ferns :dueDate "soon")])]
    (is (= ["Water the ferns"] (:unreadable-dates (answer ["card"] undated))))))

(deftest cut-tasks-are-asked-for-before-anything-is-told
  (let [cut {:id "cut" :content "Long one" :descriptionPreview "Once…"}]
    (is (= {:unread [{:tool "fetch-object" :arguments {:type "task" :id "cut"}}]}
           (answer ["card"] (update found :tasks conj cut))))
    (is (= 2 (count (:deadlines (answer ["card"] (update found :tasks conj cut (assoc form :id "cut")))))))))

(deftest input-that-cannot-be-trusted-is-refused
  (is (= {:refused :unknown-plan} (answer ["queries"] nil) (answer ["card"] {:tasks []})))
  (is (= {:refused :unreadable-tasks}
         (answer ["card"] (dissoc found :tasks))
         (answer ["card"] (assoc found :tasks [{}]))
         (answer ["card"] (assoc found :finished [{}]))
         (answer ["card" "--strategies=quiet-area"] (dissoc found :finished))))
  (testing "tasks read on another day would leave out part of the week"
    (is (= {:refused :day-changed}
           (answer ["card"] (assoc found :today "2026-12-30"))
           (answer ["card"] (dissoc found :today))))))

(deftest the-other-commands-need-no-input
  (is (= {:server "todoist" :tool "user-info" :arguments {}} (answer ["account-query"] nil)))
  (is (= {:ready true} (answer ["check-config"] nil)))
  (is (match? {:configured ["nearest-deadline" "oldest-overdue"]
               :strategies #(= 9 (count %))}
              (answer ["strategies"] nil)))
  (is (re-find #"--strategies=" (:help (answer ["help"] nil))))
  (is (= {:refused :unknown-command} (answer ["publish"] nil))))

(deftest unusable-settings-stop-every-command-but-help
  (let [broken (assoc settings :week-ends-on nil)
        run (fn [& words] (command/answer broken strategies/all new-years-eve (command/request words) found))]
    (doseq [word ["check-config" "account-query" "strategies" "queries" "card"]]
      (is (= {:refused :invalid-settings :settings [[:week-ends-on]]} (run word)) word))
    (is (:help (run "help")))))

(deftest every-refusal-is-explained
  (doseq [reason [:unknown-command :invalid-settings :unreadable-settings :unreadable-input :unknown-plan
                  :unknown-timezone :unreadable-tasks :day-changed :unknown-strategy :too-many-top-tasks
                  :unknown-current-task]]
    (is (re-find #"\w{3}" (str (command/explanations reason))) reason)))
