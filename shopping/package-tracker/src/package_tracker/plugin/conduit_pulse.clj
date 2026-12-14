(ns package-tracker.plugin.conduit-pulse
  (:require [package-tracker.plugin.delivery :as delivery]))

(defrecord ConduitPulsePlugin [pulse-add!]
  delivery/DeliveryPlugin
  (deliver-reminder! [_ reminder]
    (assoc (pulse-add! (select-keys reminder [:what :when]))
           :adapter :hermes-conduit)))
