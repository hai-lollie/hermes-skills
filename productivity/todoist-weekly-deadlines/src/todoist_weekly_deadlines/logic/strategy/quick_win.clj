(ns todoist-weekly-deadlines.logic.strategy.quick-win
  (:require [todoist-weekly-deadlines.logic.order :as order]))

(defn candidates
  "The tasks that are short or labelled as quick, by priority and then by length."
  [{{:keys [quick-win]} :settings :keys [tasks]}]
  (let [{:keys [labels most-minutes]} quick-win
        quick-label (set labels)
        length #(or (:minutes %) most-minutes)]
    (->> tasks
         (filter #(or (some quick-label (:labels %))
                      (some-> (:minutes %) (<= most-minutes))))
         (sort-by (juxt order/importance length :title)))))
