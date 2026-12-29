(ns newsletter-unsubscribe.schedule-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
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

(deftest a-schedule-without-a-usable-timezone-names-the-setting-test
  (doseq [timezone [nil "" "Mars/Olympus" "-03:00" :utc]]
    (let [refused (try (schedule/cron-schedules {:timezone timezone :weekdays [:monday] :times ["09:00"]})
                       (catch clojure.lang.ExceptionInfo refusal refusal))]
      (is (= {:reason :invalid-timezone :setting [:schedule :timezone]} (ex-data refused)) (pr-str timezone))
      (is (re-find #":schedule :timezone .+ config\.local\.edn" (ex-message refused))))))

(deftest the-public-config-has-times-but-leaves-the-timezone-to-the-user-test
  (let [{:keys [schedule]} (edn/read-string (slurp "config.edn"))]
    (is (= :invalid-timezone (try (schedule/cron-schedules schedule)
                                  (catch clojure.lang.ExceptionInfo refusal (:reason (ex-data refusal))))))
    (is (= ["0 9 * * 1"] (mapv :schedule (schedule/cron-schedules (assoc schedule :timezone "Europe/Paris")))))))

(deftest delivery-times-outside-strict-hh-mm-are-refused-test
  (doseq [fixed-time ["9:00" "24:00" "09:60" "09:00:00" 900 nil]]
    (is (= {:fixed-time fixed-time}
           (try
             (schedule/cron-schedules {:timezone "America/Sao_Paulo" :weekdays [:monday] :times [fixed-time]})
             :accepted
             (catch clojure.lang.ExceptionInfo refusal
               (ex-data refusal))))
        (pr-str fixed-time))))
