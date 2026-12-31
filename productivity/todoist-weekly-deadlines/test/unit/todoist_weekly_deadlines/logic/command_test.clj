(ns todoist-weekly-deadlines.logic.command-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test :refer [match?]]
            [todoist-weekly-deadlines.logic.command :as command])
  (:import [java.time Instant]))

(def settings {:timezone nil :week-ends-on :sunday :excluded-labels ["waiting"] :deadline-marker "Hard deadline:"
               :todoist {:server "todoist" :filters ["p1"]} :focus {:max 2 :days-ahead 14 :most-offered 2}
               :card {:title "My week"} :skill-steer "/home/user/steer.md"})

(def new-years-eve
  "Already 2027 in UTC."
  (Instant/parse "2027-01-01T02:00:00Z"))

(def free {:plan "Todoist Free" :timezone "America/Halifax"})

(def ferns {:id "ferns" :content "Water the ferns" :priority "p1" :dueDate "2027-01-12" :labels ["quick"]})

(def form {:id "form" :content "Send the form" :priority "p2" :description "Hard deadline: 2027-01-02"})

(def book {:id "book" :content "Return the book" :priority "p1" :dueDate "whenever"})

(def parcel {:id "parcel" :content "Await the parcel" :priority "p1" :labels ["waiting"]})

(def found {:account free :tasks [ferns form book parcel]})

(defn- answer
  "Run one command line on New Year's Eve."
  [command-line input]
  (command/answer settings new-years-eve (command/request command-line) input))

(deftest a-command-line-is-one-command-with-its-picks
  (is (= {:command :card :focus ["a" "b"]} (command/request ["card" "--focus=a, b,"])))
  (is (= {:command :card :focus []} (command/request ["card"]) (command/request ["card" "--focus="])))
  (is (= {:command :review} (command/request ["review"])))
  (is (= {:command :help} (command/request []) (command/request ["help"]) (command/request ["--help"])))
  (doseq [unknown [["publish"] ["review" "now"] ["card" "--focus" "a"] ["card" "--focus=a" "b"] ["review" "--focus=a"]]]
    (is (= {:refused :unknown-command} (command/request unknown)) (pr-str unknown))))

(deftest the-account-decides-what-today-is
  (is (match? [{:arguments {:startDate "2026-12-31" :daysCount 15}} {} {} {}]
              (:calls (answer ["queries"] {:account free}))))
  (is (match? [{:arguments {:startDate "2027-01-01"}} {} {} {} {}]
              (:calls (answer ["queries"] {:account {:plan "Todoist Pro" :timezone "UTC"}})))))

(deftest a-review-tells-the-weeks-deadlines-and-what-to-pick-from
  (is (= {:today "2026-12-31"
          :week-end "2027-01-03"
          :deadlines [{:id "form" :title "Send the form" :when "Sat 2 Jan" :priority "p2" :labels []}]
          :offered [{:id "ferns" :title "Water the ferns" :when "Tue 12 Jan" :priority "p1" :labels ["quick"]}
                    {:id "book" :title "Return the book" :when "No date" :priority "p1" :labels []}]
          :left-out 1
          :max-focus 2
          :unreadable-dates ["book"]
          :new-deadlines "Add this line to the task description: Hard deadline: YYYY-MM-DD"
          :skill-steer "/home/user/steer.md"}
         (answer ["review"] found))))

(deftest the-card-holds-the-picked-focus
  (is (match? {:card {:title "My week"
                      :entry {:facts {:body {:table {:rows [["Focus 1" "Water the ferns" "Tue 12 Jan"]
                                                            ["Focus 2" "Send the form" "Sat 2 Jan"]
                                                            ["This week" "Send the form" "Sat 2 Jan"]]}}}}}
               :text #"(?s)^\*\*Focus\*\*\n1\. Water the ferns.*Deadlines this week"
               :unreadable-dates ["book"]}
              (answer ["card" "--focus=ferns,form"] found)))
  (testing "a task that was not offered can still be picked"
    (is (nil? (:refused (answer ["card" "--focus=form"] found))))))

(deftest a-pick-outside-the-limits-is-refused
  (is (= {:refused :too-many-focus-tasks :max 2} (answer ["card" "--focus=ferns,form,book"] found)))
  (is (= {:refused :excluded-focus-task :ids ["parcel"]} (answer ["card" "--focus=parcel"] found))))

(deftest cut-tasks-are-asked-for-before-anything-is-told
  (let [cut {:id "cut" :content "Long one" :descriptionPreview "Once…"}]
    (doseq [command-line [["review"] ["card" "--focus=ferns"]]]
      (is (= {:unread [{:tool "fetch-object" :arguments {:type "task" :id "cut"}}]}
             (answer command-line (update found :tasks conj cut)))))
    (is (= "Sat 2 Jan" (-> (answer ["review"] (update found :tasks conj cut (assoc form :id "cut")))
                           :deadlines first :when)))))

(deftest input-that-cannot-be-trusted-is-refused
  (is (= {:refused :unknown-plan} (answer ["queries"] nil) (answer ["review"] {:tasks []})))
  (is (= {:refused :unreadable-tasks}
         (answer ["review"] {:account free})
         (answer ["card"] {:account free :tasks [{}]}))))

(deftest the-other-commands-need-no-input
  (is (= {:server "todoist" :tool "user-info" :arguments {}} (answer ["account-query"] nil)))
  (is (= {:ready true} (answer ["check-config"] nil)))
  (is (re-find #"bb week card --focus=" (:help (answer ["help"] nil))))
  (is (= {:refused :unknown-command} (answer ["publish"] nil))))

(deftest unusable-settings-stop-every-command-but-help
  (let [broken (assoc settings :week-ends-on nil)
        run (fn [command-line] (command/answer broken new-years-eve (command/request command-line) found))]
    (doseq [command-line [["check-config"] ["account-query"] ["queries"] ["review"] ["card" "--focus=ferns"]]]
      (is (= {:refused :invalid-settings :settings [[:week-ends-on]]} (run command-line)) (pr-str command-line)))
    (is (:help (run ["help"])))))

(deftest every-refusal-is-explained
  (doseq [reason [:unknown-command :invalid-settings :unreadable-settings :unreadable-input :unknown-plan
                  :unknown-timezone :unreadable-tasks :no-focus-task :too-many-focus-tasks :repeated-focus-task
                  :excluded-focus-task :unknown-focus-task]]
    (is (re-find #"\w{3}" (str (command/explanations reason))) reason)))
