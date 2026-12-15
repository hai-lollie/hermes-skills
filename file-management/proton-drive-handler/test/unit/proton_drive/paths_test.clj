(ns proton-drive.paths-test
  (:require [clojure.test :refer [deftest is]]
            [proton-drive.logic.paths :as paths]))

(deftest configured-root-and-relative-folder-are-joined-test
  (is (= "Invoices/2026/health" (paths/join-path "Invoices" "2026/health"))))

(deftest unsafe-remote-paths-are-rejected-test
  (doseq [unsafe-path ["/etc/passwd" "../secret" "2026//health" "2026/../secret" "2026\\health"]]
    (is (= :invalid-path
           (try
             (paths/join-path "Invoices" unsafe-path)
             (catch clojure.lang.ExceptionInfo exception
               (:reason (ex-data exception))))))))

(deftest unsafe-root-segments-are-rejected-test
  (is (= :invalid-path
         (try
           (paths/join-path "safe/../evil" "2026")
           (catch clojure.lang.ExceptionInfo exception
             (:reason (ex-data exception)))))))

(deftest absolute-and-trailing-empty-path-segments-are-rejected-test
  (doseq [unsafe-path ["/" "2026/" "safe/"]]
    (is (= :invalid-path
           (try
             (paths/join-path "Invoices" unsafe-path)
             (catch clojure.lang.ExceptionInfo exception
               (:reason (ex-data exception))))))))
