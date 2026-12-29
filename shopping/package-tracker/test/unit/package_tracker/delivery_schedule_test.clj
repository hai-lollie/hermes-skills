(ns package-tracker.delivery-schedule-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [package-tracker.logic.delivery-schedule :as schedule])
  (:import [clojure.lang ExceptionInfo]))

(deftest fixed-times-become-independent-cron-schedules-test
  (is (match? [{:time "03:00"
                :schedule "0 3 * * *"
                :timezone "America/Sao_Paulo"}
               {:time "10:05"
                :schedule "5 10 * * *"
                :timezone "America/Sao_Paulo"}]
              (schedule/cron-schedules
               {:timezone "America/Sao_Paulo"
                :times ["03:00" "10:05"]}))))

(deftest invalid-fixed-times-are-refused-test
  (doseq [fixed-time ["3:00" "24:00" "12:60" "03h00" ""]]
    (is (thrown-with-msg?
         ExceptionInfo
         #"Invalid delivery time"
         (schedule/cron-schedules
          {:timezone "America/Sao_Paulo" :times [fixed-time]}))
        (str "refused invalid fixed time: " (pr-str fixed-time)))))

(deftest duplicate-fixed-times-are-refused-test
  (is (thrown-with-msg?
       ExceptionInfo
       #"Duplicate delivery time"
       (schedule/cron-schedules
        {:timezone "America/Sao_Paulo" :times ["03:00" "03:00"]}))))

(deftest a-schedule-without-a-usable-timezone-names-the-setting-test
  (doseq [timezone [nil "" "Mars/Olympus" "-03:00" :utc]]
    (let [refused (try (schedule/cron-schedules {:timezone timezone :times ["03:00"]})
                       (catch ExceptionInfo refusal refusal))]
      (is (match? {:reason :invalid-timezone :problems [[[:schedule :timezone] string?]]} (ex-data refused))
          (pr-str timezone))
      (is (re-find #":schedule :timezone\] .+ config\.local\.edn" (ex-message refused))))))

(deftest the-public-config-has-times-but-leaves-the-timezone-to-the-user-test
  (let [{:keys [schedule]} (edn/read-string (slurp "config.edn"))]
    (is (= :invalid-timezone (try (schedule/cron-schedules schedule)
                                  (catch ExceptionInfo refusal (:reason (ex-data refusal))))))
    (is (= ["0 3 * * *" "0 10 * * *" "0 15 * * *" "0 21 * * *"]
           (mapv :schedule (schedule/cron-schedules (assoc schedule :timezone "Europe/Paris")))))))
