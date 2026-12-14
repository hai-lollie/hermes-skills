(ns package-tracker.delivery-selection-test
  (:require [clojure.test :refer [deftest is]]
            [package-tracker.plugin.delivery :as delivery]
            [package-tracker.plugin.delivery-selection :as selection]))

(deftest missing-conduit-dependency-selects-scheduler-chat-test
  (let [plugin (selection/delivery-plugin {:scheduler-publish! identity})
        response (delivery/deliver-reminder! plugin {:shipment-id "order:1" :what "Shipped."})]
    (is (= :default-scheduler (:adapter response)))))

(deftest injected-pulse-effect-selects-conduit-test
  (let [plugin (selection/delivery-plugin {:pulse-add! (fn [_] {:id 1})
                                           :scheduler-publish! identity})
        response (delivery/deliver-reminder! plugin {:shipment-id "order:2" :what "Shipped."})]
    (is (= :hermes-conduit (:adapter response)))))
