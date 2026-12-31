(ns todoist-weekly-deadlines.plugin.strategies
  (:require [todoist-weekly-deadlines.plugin.strategy.due-today-and-tomorrow :as due-today-and-tomorrow]
            [todoist-weekly-deadlines.plugin.strategy.nearest-deadline :as nearest-deadline]
            [todoist-weekly-deadlines.plugin.strategy.next-step :as next-step]
            [todoist-weekly-deadlines.plugin.strategy.oldest-overdue :as oldest-overdue]
            [todoist-weekly-deadlines.plugin.strategy.priority-and-overdue :as priority-and-overdue]
            [todoist-weekly-deadlines.plugin.strategy.quick-win :as quick-win]
            [todoist-weekly-deadlines.plugin.strategy.quiet-area :as quiet-area]
            [todoist-weekly-deadlines.plugin.strategy.random :as random]
            [todoist-weekly-deadlines.plugin.strategy.related-to-last-done :as related-to-last-done]))

(def all
  "Every strategy there is. A new one is a file in logic/strategy, one in plugin/strategy and a line here."
  [nearest-deadline/strategy
   due-today-and-tomorrow/strategy
   priority-and-overdue/strategy
   oldest-overdue/strategy
   related-to-last-done/strategy
   quick-win/strategy
   next-step/strategy
   quiet-area/strategy
   random/strategy])
