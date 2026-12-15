(ns newsletter-unsubscribe.schedule-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [newsletter-unsubscribe.logic.schedule :as schedule]))

(deftest monday-morning-becomes-one-weekly-cron-schedule-test
  (is (match? [{:time "09:00" :schedule "0 9 * * 1" :timezone "America/Sao_Paulo"}]
              (schedule/cron-schedules {:timezone "America/Sao_Paulo"
                                        :weekdays [:monday]
                                        :times ["09:00"]}))))

(deftest empty-schedules-return-no-cron-entries-test
  (doseq [delivery-schedule [{:weekdays [] :times []}
                             {:weekdays nil :times nil}
                             {:weekdays [:monday] :times []}
                             {:weekdays [] :times ["09:00"]}]]
    (is (= [] (schedule/cron-schedules delivery-schedule)))))
