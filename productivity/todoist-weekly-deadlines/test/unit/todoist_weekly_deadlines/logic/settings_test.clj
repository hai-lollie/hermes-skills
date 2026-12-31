(ns todoist-weekly-deadlines.logic.settings-test
  (:require [clojure.test :refer [deftest is testing]]
            [todoist-weekly-deadlines.logic.settings :as settings]))

(def usable {:timezone nil :week-ends-on :sunday :excluded-labels ["someday"]
             :deadline-marker "Hard deadline:" :todoist {:server "todoist" :filters ["p1"]}
             :focus {:max 3 :days-ahead 14 :most-offered 40} :card {:title "Focus"}
             :skill-steer "/home/user/steer.md"})

(deftest local-values-are-laid-over-the-public-ones
  (is (= {:timezone "UTC" :focus {:max 2 :days-ahead 14} :excluded-labels ["b"]}
         (settings/merged {:timezone nil :focus {:max 3 :days-ahead 14} :excluded-labels ["a"]}
                          {:timezone "UTC" :focus {:max 2} :excluded-labels ["b"]})))
  (is (= {:timezone nil} (settings/merged {:timezone nil} nil))))

(deftest a-local-value-that-is-no-group-replaces-one-to-be-refused-later
  (is (= {:focus 3 :card {:title "a"}} (settings/merged {:focus {:max 3} :card nil} {:focus 3 :card {:title "a"}}))))

(deftest usable-settings-have-no-problems
  (is (= [] (settings/problems usable)))
  (is (= [] (settings/problems (assoc usable :timezone "America/Halifax" :excluded-labels []
                                      :todoist {:server "t" :filters []}))))
  (testing "the outermost values still fit"
    (is (= [] (settings/problems (assoc usable :focus {:max 1 :days-ahead 0 :most-offered 1}))))
    (is (= [] (settings/problems (assoc usable :focus {:max 10 :days-ahead 29 :most-offered 200}
                                        :card {:title (apply str (repeat 80 "a"))}))))))

(deftest each-unusable-setting-is-named
  (doseq [[path unusable] [[[:timezone] ["" "Mars/Base" 5]]
                           [[:week-ends-on] [nil :someday "sunday"]]
                           [[:excluded-labels] [nil "someday" [""] ["a" :someday]]]
                           [[:deadline-marker] [nil "" " " "**:" 5]]
                           [[:todoist :server] [nil "" "two words" 5]]
                           [[:todoist :filters] [nil "p1" ["p1" " "] [5]]]
                           [[:focus :max] [nil 0 11 2.5 "3"]]
                           [[:focus :days-ahead] [nil -1 30 "14"]]
                           [[:focus :most-offered] [nil 0 201]]
                           [[:card :title] [nil " " 5 (apply str (repeat 81 "a"))]]
                           [[:skill-steer] [nil "" "steer.md" "/a/${HOME}/steer.md"]]]
          value unusable]
    (is (= [path] (settings/problems (assoc-in usable path value))) (pr-str path value)))
  (testing "a misspelled setting is named too, since it would change nothing"
    (is (= [[:exclude-labels]] (settings/problems (assoc usable :exclude-labels ["x"]))))
    (is (= [[:focus :maximum]] (settings/problems (assoc-in usable [:focus :maximum] 3)))))
  (testing "a value where a group of settings belongs"
    (is (= [[:focus :max] [:focus :days-ahead] [:focus :most-offered]] (settings/problems (assoc usable :focus 3))))))
