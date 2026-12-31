(ns todoist-weekly-deadlines.logic.strategy.related-to-last-done
  (:require [todoist-weekly-deadlines.logic.order :as order]))

(defn- closeness
  "How much a task has in common with another: its parent, section, project and labels."
  [done task]
  (let [alike? #(and (some? (% done)) (= (% done) (% task)))]
    (+ (if (alike? :parent) 4 0)
       (if (alike? :section) 2 0)
       (if (alike? :project) 1 0)
       (count (filter (set (:labels done)) (:labels task))))))

(defn candidates
  "The tasks closest to the current task, or else to the last finished one."
  [{:keys [today tasks finished current]}]
  (when-let [done (or current (last (sort-by :finished-at finished)))]
    (->> tasks
         (remove #(= (:id done) (:id %)))
         (map (juxt #(closeness done %) identity))
         (filter (comp pos? first))
         (sort-by (fn [[close task]]
                    [(- close) (order/importance task) (order/days-away today task) (:title task)]))
         (map second))))
