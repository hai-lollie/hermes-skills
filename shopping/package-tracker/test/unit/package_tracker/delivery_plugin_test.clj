(ns package-tracker.delivery-plugin-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [package-tracker.plugin.delivery :as delivery]
            [package-tracker.plugin.scheduler-chat :as scheduler]))

(deftest scheduler-plugin-publishes-a-regular-chat-reminder-test
  (let [published (atom [])
        plugin (scheduler/->SchedulerChatPlugin #(swap! published conj %))
        reminder {:shipment-id "order:1001" :what "Bookshop order 1001: Shipped."}
        response (delivery/deliver-reminder! plugin reminder)]
    (is (= ["Bookshop order 1001: Shipped."] @published))
    (is (match? {:id "scheduler:order:1001" :adapter :default-scheduler}
                response))))
