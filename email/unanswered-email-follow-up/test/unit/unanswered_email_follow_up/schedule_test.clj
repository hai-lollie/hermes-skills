(ns unanswered-email-follow-up.schedule-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [unanswered-email-follow-up.logic.schedule :as schedule]))

(deftest monday-and-thursday-mornings-become-two-cron-schedules-test
  (is (match? [{:schedule "0 8 * * 1" :timezone "America/Sao_Paulo"}
               {:schedule "0 8 * * 4" :timezone "America/Sao_Paulo"}]
              (schedule/cron-schedules {:timezone "America/Sao_Paulo"
                                        :weekdays [:monday :thursday]
                                        :times ["08:00"]}))))

(deftest empty-schedules-return-no-cron-entries-test
  (doseq [delivery-schedule [{:weekdays [] :times []}
                             {:weekdays nil :times nil}
                             {:weekdays [:monday] :times []}
                             {:weekdays [] :times ["08:00"]}]]
    (is (= [] (schedule/cron-schedules delivery-schedule)))))

(deftest delivery-times-that-are-not-strict-hours-and-minutes-are-refused-test
  (doseq [fixed-time [nil 8 "" "8:00" "24:00" "08:60" "08:00:00"]]
    (is (= {:fixed-time fixed-time}
           (try
             (schedule/cron-schedules {:timezone "UTC" :weekdays [:monday] :times [fixed-time]})
             (catch clojure.lang.ExceptionInfo refusal (ex-data refusal))))
        (pr-str fixed-time))))
