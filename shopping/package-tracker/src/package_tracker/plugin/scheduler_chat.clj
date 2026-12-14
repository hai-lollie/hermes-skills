(ns package-tracker.plugin.scheduler-chat
  (:require [package-tracker.plugin.delivery :as delivery]))

(defrecord SchedulerChatPlugin [publish!]
  delivery/DeliveryPlugin
  (deliver-reminder! [_ reminder]
    (publish! (:what reminder))
    {:id (str "scheduler:" (:shipment-id reminder))
     :adapter :default-scheduler}))
