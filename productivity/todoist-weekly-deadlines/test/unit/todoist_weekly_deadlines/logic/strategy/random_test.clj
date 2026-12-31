(ns todoist-weekly-deadlines.logic.strategy.random-test
  (:require [clojure.test :refer [deftest is]]
            [todoist-weekly-deadlines.logic.strategy.random :as random]
            [todoist-weekly-deadlines.tasks :refer [ids task today]]))

(def many (mapv #(task (str "t" %) nil) (range 20)))

(deftest a-draw-holds-for-the-whole-day
  (let [drawn (ids (random/candidates {:today today :tasks many}))]
    (is (= drawn (ids (random/candidates {:today today :tasks (shuffle many)}))))
    (is (= (set (ids many)) (set drawn)))
    (is (not= (ids many) drawn))
    (is (not= drawn (ids (random/candidates {:today (.plusDays today 1) :tasks many}))))))
