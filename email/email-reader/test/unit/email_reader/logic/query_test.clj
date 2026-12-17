(ns email-reader.logic.query-test
  (:require [clojure.test :refer [deftest is testing]]
            [email-reader.logic.query :as query]))

(deftest lookback-and-any-term-test
  (testing "a lookback in days and any of the terms, multi-word terms quoted as phrases"
    (is (= ["date:45d" "(tracking or \"pedido enviado\" or rastreio)"]
           (query/lookback-and-any-term 45 ["tracking" "pedido enviado" "rastreio"]))))
  (testing "without terms only the lookback is searched"
    (is (= ["date:7d"] (query/lookback-and-any-term 7 [])))))
