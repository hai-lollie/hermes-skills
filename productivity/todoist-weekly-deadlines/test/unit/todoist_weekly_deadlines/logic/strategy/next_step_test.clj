(ns todoist-weekly-deadlines.logic.strategy.next-step-test
  (:require [clojure.test :refer [deftest is testing]]
            [todoist-weekly-deadlines.logic.strategy.next-step :as next-step]
            [todoist-weekly-deadlines.tasks :refer [ids task today]]))

(defn- offered
  "The titles offered from some titles in one section."
  [& titles]
  (set (map :title (next-step/candidates {:today today
                                          :tasks (map-indexed #(task (str %1) nil :title %2 :section "s") titles)}))))

(deftest only-the-first-step-of-a-series-is-offered
  (is (= #{"Study 02: Sharding"} (offered "Study 10: Storage" "Study 02: Sharding" "Study 03: Migration")))
  (is (= #{"02 Read chapter 2"} (offered "03 Read chapter 3" "10 Read the end" "02 Read chapter 2")))
  (is (= #{"Quest 2 part 3, green"} (offered "Quest 2 part 4, serve" "Quest 2 part 3, green")))
  (testing "letter case and leading zeros do not split a series"
    (is (= #{"study 2: b"} (offered "Study 03: c" "study 2: b")))))

(deftest a-number-alone-does-not-make-a-series
  (is (= #{} (offered "3 lemons for the cake" "2 bottles of milk" "Read volume 15 (last one)" "Buy tea")))
  (testing "one clear number is enough for its whole series, wherever it is"
    (is (= ["a"] (ids (next-step/candidates {:today today
                                             :tasks [(task "a" nil :title "2 Mix" :priority "p1")
                                                     (task "b" nil :title "03 Bake")]})))))
  (testing "a lone step that is clearly numbered is one"
    (is (= #{"Study 10: Storage" "07 Read on"} (offered "Study 10: Storage" "07 Read on")))
    (is (= #{"1. Boil water"} (offered "1. Boil water")))))

(deftest of-two-steps-with-one-number-the-more-important-is-offered
  (let [steps [(task "a" nil :title "01 Dig") (task "b" nil :title "01 Rake" :priority "p1")]]
    (is (= ["b"]
           (ids (next-step/candidates {:today today :tasks steps}))
           (ids (next-step/candidates {:today today :tasks (reverse steps)}))))))

(deftest each-place-has-its-own-series
  (is (= ["b1" "a1"]
         (ids (next-step/candidates
               {:today today
                :tasks [(task "a1" nil :title "01 Dig" :section "s" :parent "a")
                        (task "a2" nil :title "02 Sow" :section "s" :parent "a" :priority "p1")
                        (task "b1" nil :title "01 Cut" :section "s" :parent "b" :priority "p1")]})))))
