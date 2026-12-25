(ns package-tracker.delivery-alert-test
  (:require [clojure.test :refer [deftest is]]
            [package-tracker.logic.delivery-alert :as delivery-alert]))

(def ^:private settings
  {:timezone "America/Sao_Paulo"
   :lead-minutes 2
   :quiet-hours {:from "22:00" :to "07:30"}})

(deftest daytime-alerts-come-right-away-test
  (is (= "2026-12-12T15:06"
         (delivery-alert/alert-time settings "2026-12-12T18:04:50Z"))))

(deftest night-alerts-wait-for-the-end-of-quiet-hours-test
  (doseq [[now alert-time] {"2026-12-13T01:04:00Z" "2026-12-13T07:30"
                            "2026-12-13T06:04:00Z" "2026-12-13T07:30"
                            "2026-12-13T00:57:00Z" "2026-12-12T21:59"
                            "2026-12-13T00:58:00Z" "2026-12-13T07:30"
                            "2026-12-13T10:27:00Z" "2026-12-13T07:30"
                            "2026-12-13T10:28:00Z" "2026-12-13T07:30"
                            "2026-12-13T10:29:00Z" "2026-12-13T07:31"}]
    (is (= alert-time (delivery-alert/alert-time settings now)) now)))

(deftest quiet-hours-within-one-day-test
  (let [siesta (assoc settings :quiet-hours {:from "13:00" :to "15:00"})]
    (is (= "2026-12-12T15:00" (delivery-alert/alert-time siesta "2026-12-12T17:00:00Z")))
    (is (= "2026-12-12T12:02" (delivery-alert/alert-time siesta "2026-12-12T15:00:00Z")))
    (is (= "2026-12-12T23:02" (delivery-alert/alert-time siesta "2026-12-13T02:00:00Z")))))

(deftest alerts-without-quiet-hours-always-come-right-away-test
  (is (= "2026-12-13T03:06"
         (delivery-alert/alert-time (dissoc settings :quiet-hours) "2026-12-13T06:04:00Z"))))

(deftest a-config-without-alert-settings-still-alerts-shortly-test
  (is (= "2026-12-13T03:06"
         (delivery-alert/alert-time {:timezone "America/Sao_Paulo"} "2026-12-13T06:04:00Z"))))

(deftest a-zero-lead-still-alerts-in-the-future-test
  (is (= "2026-12-12T15:05"
         (delivery-alert/alert-time (assoc settings :lead-minutes 0) "2026-12-12T18:04:45Z"))))
