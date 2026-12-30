(ns firecrawl-web.logic.slots-test
  (:require [clojure.test :refer [deftest is testing]]
            [firecrawl-web.logic.slots :as slots]))

(deftest an-account-shares-its-places-with-other-programs
  (testing "the account's limit less the places left free, and always at least one"
    (is (= [3 24 1 1] (map #(slots/usable {:max :auto :leave-free 1} %) [4 25 2 1])))
    (is (= [4 1] (map #(slots/usable {:max :auto :leave-free %} 4) [0 9]))))
  (testing "a configured number lowers the limit and never raises it"
    (is (= [2 3 3] (map #(slots/usable {:max % :leave-free 1} 4) [2 4 50]))))
  (testing "without an answer from the provider, the smallest plan is assumed"
    (is (= [1 1 2]
           (map #(slots/usable % nil) [{:max :auto :leave-free 1} {:max 50 :leave-free 1} {:max 50 :leave-free 0}])))))

(deftest many-pages-leave-a-place-for-a-single-one
  (is (= [2 2 1 1 1] (map (fn [[usable pages]] (slots/for-pages usable pages)) [[3 50] [3 2] [3 1] [2 50] [1 50]]))))

(deftest the-limit-is-read-from-the-providers-answer
  (is (= {:most 4 :active 1} (slots/parallel {:maxConcurrency 4 :activeJobsInQueue 1})))
  (is (= [nil nil nil] (map (comp :most slots/parallel) [{} {:maxConcurrency "4"} {:maxConcurrency 0}]))))
