(ns todoist-weekly-deadlines.logic.top-test
  (:require [clojure.test :refer [deftest is testing]]
            [todoist-weekly-deadlines.logic.top :as top]
            [todoist-weekly-deadlines.tasks :refer [task]]))

(defn- picked
  "The picks as pairs of an id and its strategy."
  [most & ranked]
  (map (juxt :id :strategy) (top/top most (map (fn [[strategy & ids]] [strategy (map #(task % nil) ids)]) ranked))))

(deftest strategies-take-turns-in-their-order
  (is (= [["a" :first] ["x" :second] ["m" :third]]
         (picked 3 [:first "a" "b" "c"] [:second "x" "y"] [:third "m"] [:fourth "z"]))))

(deftest a-strategy-whose-best-is-taken-gives-its-next-one
  (is (= [["a" :first] ["b" :second] ["c" :third]]
         (picked 3 [:first "a"] [:second "a" "b"] [:third "a" "b" "c"]))))

(deftest a-strategy-that-finds-nothing-is-passed-over
  (is (= [["a" :second] ["b" :fourth]] (picked 2 [:first] [:second "a"] [:third "a"] [:fourth "b"]))))

(deftest turns-start-again-until-there-are-enough
  (is (= [["a" :first] ["x" :second] ["b" :first] ["y" :second]]
         (picked 4 [:first "a" "b" "c"] [:second "x" "y"])))
  (testing "or until nothing is left"
    (is (= [["a" :first] ["b" :first]] (picked 9 [:first "a" "b"] [:second "a"])))
    (is (= [] (picked 3 [:first]) (picked 3)))))
