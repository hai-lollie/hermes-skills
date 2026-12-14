(ns package-tracker.plugin.delivery)

(defprotocol DeliveryPlugin
  "Deliver package reminders through an injected notification provider."
  (deliver-reminder! [plugin reminder]
    "Deliver one reminder and return its provider acknowledgement."))
