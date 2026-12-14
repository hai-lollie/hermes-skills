(ns package-tracker.conduit-plugin-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [package-tracker.plugin.conduit-pulse :as conduit]
            [package-tracker.plugin.delivery :as delivery]))

(deftest conduit-plugin-calls-the-injected-pulse-effect-test
  (let [requests (atom [])
        pulse-add! (fn [request]
                     (swap! requests conj request)
                     {:id 42 :comes-at "2026-12-15"})
        plugin (conduit/->ConduitPulsePlugin pulse-add!)
        response (delivery/deliver-reminder! plugin
                                             {:shipment-id "tracking:AB1"
                                              :what "Bookshop: Shipped."
                                              :when "2026-12-15"})]
    (is (= [{:what "Bookshop: Shipped." :when "2026-12-15"}] @requests))
    (is (match? {:id 42 :adapter :hermes-conduit :comes-at "2026-12-15"}
                response))))
