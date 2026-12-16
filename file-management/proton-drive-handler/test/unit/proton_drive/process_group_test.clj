(ns proton-drive.process-group-test
  (:require [clojure.test :refer [deftest is testing]]
            [proton-drive.logic.process-group :as process-group]))

(deftest only-a-no-match-answer-confirms-the-group-is-gone-test
  (testing "pgrep exit 1 means no process matched"
    (is (true? (process-group/group-gone? {:exit 1}))))
  (testing "a match, an error or a timed-out probe stays unconfirmed"
    (is (false? (process-group/group-gone? {:exit 0})))
    (is (false? (process-group/group-gone? {:exit 2})))
    (is (false? (process-group/group-gone? nil)))))
