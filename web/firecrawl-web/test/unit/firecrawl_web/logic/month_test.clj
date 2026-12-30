(ns firecrawl-web.logic.month-test
  (:require [clojure.test :refer [deftest is testing]]
            [firecrawl-web.logic.month :as month])
  (:import [java.time Instant]))

(deftest a-month-runs-between-two-midnights-of-the-users-zone
  (testing "in the middle of a month"
    (is (= ["2026-03-01T00:00:00Z" "2026-04-01T00:00:00Z"]
           (month/bounds "UTC" (Instant/parse "2026-03-15T12:00:00Z")))))
  (testing "a moment that is already next month where the user lives"
    (is (= ["2026-01-31T15:00:00Z" "2026-02-28T15:00:00Z"]
           (month/bounds "Asia/Tokyo" (Instant/parse "2026-01-31T15:00:00Z")))))
  (testing "one second earlier it is still the old month, and the year turns"
    (is (= ["2025-12-31T15:00:00Z" "2026-01-31T15:00:00Z"]
           (month/bounds "Asia/Tokyo" (Instant/parse "2026-01-31T14:59:59Z")))))
  (testing "a month in which the clocks change"
    (is (= ["2026-03-01T00:00:00Z" "2026-03-31T23:00:00Z"]
           (month/bounds "Europe/Lisbon" (Instant/parse "2026-03-10T00:00:00Z"))))))

(deftest a-month-is-named-by-year-and-number
  (is (= (Instant/parse "2026-01-31T15:00:00Z") (month/starting "Asia/Tokyo" "2026-02")))
  (is (= [nil nil nil nil] (map #(month/starting "UTC" %) ["2026-13" "2026" "March" nil]))))
