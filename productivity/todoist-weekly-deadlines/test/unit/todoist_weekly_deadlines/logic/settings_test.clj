(ns todoist-weekly-deadlines.logic.settings-test
  (:require [clojure.test :refer [deftest is testing]]
            [todoist-weekly-deadlines.logic.settings :as settings]))

(def usable {:timezone nil :week-ends-on :sunday :excluded-labels ["someday"] :excluded-projects ["6abc"]
             :deadline-marker "Hard deadline:" :todoist {:server "todoist"}
             :top {:max 3 :days-ahead 14 :strategies [:oldest :random]}
             :quick-win {:labels ["quick"] :most-minutes 30} :card {:title "Week"} :inbox {:feed "Todoist"}
             :skill-steer "/home/user/steer.md"})

(defn- problems
  "The problems of some settings when two strategies exist."
  [settings]
  (settings/problems settings #{:oldest :random}))

(deftest local-values-are-laid-over-the-public-ones
  (is (= {:timezone "UTC" :top {:max 2 :days-ahead 14} :excluded-labels ["b"]}
         (settings/merged {:timezone nil :top {:max 3 :days-ahead 14} :excluded-labels ["a"]}
                          {:timezone "UTC" :top {:max 2} :excluded-labels ["b"]})))
  (is (= {:timezone nil} (settings/merged {:timezone nil} nil))))

(deftest a-local-value-that-is-no-group-replaces-one-to-be-refused-later
  (is (= {:top 3 :card {:title "a"}} (settings/merged {:top {:max 3} :card nil} {:top 3 :card {:title "a"}}))))

(deftest usable-settings-have-no-problems
  (is (= [] (problems usable)))
  (is (= [] (problems (assoc usable :timezone "America/Halifax" :excluded-labels [] :excluded-projects []
                             :quick-win {:labels [] :most-minutes 1} :card {:title (apply str (repeat 80 "🎀"))}
                             :inbox {:feed (apply str (repeat 60 "a"))}))))
  (testing "the outermost numbers still fit"
    (is (= [] (problems (update usable :top merge {:max 1 :days-ahead 0 :strategies [:random]}))))
    (is (= [] (problems (-> (update usable :top merge {:max 10 :days-ahead 90})
                            (assoc-in [:quick-win :most-minutes] 480)))))))

(deftest each-unusable-setting-is-named
  (doseq [[path unusable] [[[:timezone] ["" "Mars/Base" 5]]
                           [[:week-ends-on] [nil :someday "sunday"]]
                           [[:excluded-labels] [nil "someday" [""] ["a" :someday]]]
                           [[:excluded-projects] [nil "6abc" [5]]]
                           [[:deadline-marker] [nil "" " " 5]]
                           [[:todoist :server] [nil "" "two words" 5]]
                           [[:top :max] [nil 0 11 2.5 "3"]]
                           [[:top :days-ahead] [nil -1 91 "14"]]
                           [[:top :strategies] [nil [] :random [:random :random] ["random"] [:random :fortune]]]
                           [[:quick-win :labels] [nil "quick"]]
                           [[:quick-win :most-minutes] [nil 0 481]]
                           [[:card :title] [nil " " 5 " Week" (apply str (repeat 81 "a"))]]
                           [[:inbox :feed] [nil " " 5 "Todoist " "\u00a0Todoist" (apply str (repeat 61 "a"))]]
                           [[:skill-steer] [nil "" "steer.md" "/a/${HOME}/steer.md"]]]
          value unusable]
    (is (= [path] (problems (assoc-in usable path value))) (pr-str path value)))
  (testing "a misspelled setting is named too, since it would change nothing"
    (is (= [[:exclude-labels]] (problems (assoc usable :exclude-labels ["x"]))))
    (is (= [[:exclude-labels]] (problems (assoc usable :exclude-labels {}))))
    (is (= [[:top :maximum]] (problems (assoc-in usable [:top :maximum] 3)))))
  (testing "a value where a group of settings belongs"
    (is (= [[:inbox :feed]] (problems (assoc usable :inbox "Todoist"))))))
