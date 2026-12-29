(ns package-tracker.page-test
  (:require [clojure.test :refer [deftest is]]
            [package-tracker.logic.page :as page]))

(deftest only-real-moments-in-utc-are-accepted-test
  (is (true? (page/iso-instant? "2027-01-31T12:00:00Z")))
  (doseq [value [nil 7 "" "now" "2027-01-31" "2027-02-30T12:00:00Z" #inst "2027-01-31T12:00:00Z"]]
    (is (false? (page/iso-instant? value)) (pr-str value))))

(deftest only-real-calendar-dates-are-accepted-test
  (is (true? (page/iso-date? "2028-02-29")))
  (doseq [value [nil 7 "" "soon" "2027-02-29" "31/01/2027" #inst "2027-01-31T12:00:00Z"]]
    (is (false? (page/iso-date? value)) (pr-str value))))

(deftest a-refusal-names-fields-and-never-values-test
  (is (= {:kept true} (page/usable {:kept true} [nil nil])))
  (let [refused (try (page/usable {:eta "private"} [nil [:eta "must be a date"] [:page "must be an address"]])
                     (catch clojure.lang.ExceptionInfo refused refused))]
    (is (= "Nothing was changed. :eta must be a date; :page must be an address." (ex-message refused)))
    (is (= {:reason :unusable-reading :problems [[:eta "must be a date"] [:page "must be an address"]]}
           (ex-data refused)))))
