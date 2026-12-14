(ns package-tracker.plugin.delivery-selection
  (:require [package-tracker.plugin.conduit-pulse :as conduit]
            [package-tracker.plugin.scheduler-chat :as scheduler]))

(defn delivery-plugin
  "Select Conduit with an injected Pulse effect, otherwise scheduler chat."
  [{:keys [pulse-add! scheduler-publish!]}]
  (if (ifn? pulse-add!)
    (conduit/->ConduitPulsePlugin pulse-add!)
    (scheduler/->SchedulerChatPlugin scheduler-publish!)))
