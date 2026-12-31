(ns todoist-weekly-deadlines.logic.top)

(defn- next-free
  "The candidates from the first one on that nobody has picked."
  [taken candidates]
  (drop-while #(contains? taken (:id %)) candidates))

(defn top
  "Up to `most` tasks: each strategy in turn gives its best free one, round after round."
  [most ranked]
  (loop [picked [] taken #{} waiting ranked later []]
    (let [[[strategy candidates] & others] waiting
          [task & rest-of-them] (next-free taken candidates)]
      (cond
        (or (= most (count picked)) (and (empty? waiting) (empty? later))) picked
        (empty? waiting) (recur picked taken later [])
        task (recur (conj picked (assoc task :strategy strategy)) (conj taken (:id task)) others
                    (conj later [strategy rest-of-them]))
        :else (recur picked taken others later)))))
