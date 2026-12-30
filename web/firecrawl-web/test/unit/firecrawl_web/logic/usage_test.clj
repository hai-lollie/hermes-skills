(ns firecrawl-web.logic.usage-test
  (:require [clojure.test :refer [deftest is testing]]
            [firecrawl-web.logic.usage :as usage]))

(def ^:private calls
  [{:at "2026-03-01T14:59:59Z" :command "search" :host nil :country "US" :outcome "ok"
    :credits 2 :tokens_returned 500 :tokens_full nil}
   {:at "2026-03-01T15:00:00Z" :command "read" :host "a.example" :country "US" :outcome "ok"
    :credits 1 :tokens_returned 300 :tokens_full 9000}
   {:at "2026-03-02T01:00:00Z" :command "read" :host "a.example" :country "JP" :outcome "stale"
    :credits 0 :tokens_returned 300 :tokens_full 9000}
   {:at "2026-03-02T02:00:00Z" :command "read" :host "b.example" :country "US" :outcome "failed"
    :credits 5 :tokens_returned nil :tokens_full nil}])

(deftest a-report-adds-up-the-calls-of-a-month
  (is (= {:calls 4 :cached 1 :credits 8 :tokens-returned 1100 :tokens-saved 17400}
         (:total (usage/report {:time-zone "Asia/Tokyo" :by :command} calls))))
  (testing "a month without calls"
    (is (= {:total {:calls 0 :cached 0 :credits 0 :tokens-returned 0 :tokens-saved 0} :groups []}
           (usage/report {:time-zone "Asia/Tokyo" :by :command} [])))))

(deftest a-report-groups-calls-with-the-most-expensive-first
  (let [credits-by (fn [grouping]
                     (mapv (juxt :group :calls :credits)
                           (:groups (usage/report {:time-zone "Asia/Tokyo" :by grouping} calls))))]
    (testing "by command, site and country"
      (is (= [["read" 3 6] ["search" 1 2]] (credits-by :command)))
      (is (= [["b.example" 1 5] ["no site" 1 2] ["a.example" 2 1]] (credits-by :site)))
      (is (= [["US" 3 8] ["JP" 1 0]] (credits-by :country))))
    (testing "by day, in the order of the days where the user lives"
      (is (= [["2026-03-01" 1 2] ["2026-03-02" 3 6]] (credits-by :day))))))

(deftest no-more-is-saved-than-would-have-been-shown
  (is (= [8700 8700 3450 0]
         (map #(get-in (usage/report {:time-zone "UTC" :by :command :most-tokens-shown %}
                                     [{:at "2026-03-01T00:00:00Z" :command "ask" :outcome "ok" :credits 0
                                       :tokens_returned 300 :tokens_full 9000}])
                       [:total :tokens-saved])
              [nil 9000 3750 200]))))

(deftest a-page-given-back-whole-saves-nothing
  (is (= 0 (get-in (usage/report {:time-zone "UTC" :by :command}
                                 [{:at "2026-03-01T00:00:00Z" :command "read" :outcome "ok" :credits 1
                                   :tokens_returned 400 :tokens_full 390}])
                   [:total :tokens-saved]))))

(deftest tokens-are-estimated-as-a-quarter-of-the-characters
  (is (= [0 0 1 1 2] (map usage/estimated-tokens [nil "" "a" "abcd" "abcde"]))))
