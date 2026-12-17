(ns email-reader.logic.backoff-test
  (:require [clojure.test :refer [deftest is testing]]
            [email-reader.logic.backoff :as backoff]))

(deftest retry-delays-test
  (testing "each retry waits twice as long as the one before"
    (is (= [2000 4000 8000]
           (backoff/retry-delays {:attempts 4 :base-delay-ms 2000 :max-delay-ms 30000}))))
  (testing "no wait grows past the cap"
    (is (= [2000 4000 8000 10000 10000]
           (backoff/retry-delays {:attempts 6 :base-delay-ms 2000 :max-delay-ms 10000}))))
  (testing "a single attempt, or a policy that names no attempts, never retries"
    (is (= [] (backoff/retry-delays {:attempts 1 :base-delay-ms 2000 :max-delay-ms 30000})))
    (is (= [] (backoff/retry-delays {:base-delay-ms 2000 :max-delay-ms 30000})))))
