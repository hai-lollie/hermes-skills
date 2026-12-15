(ns nfe-archiver.response-headers-test
  (:require [clojure.test :refer [deftest is]]
            [nfe-archiver.plugin.download]))

(deftest header-whitespace-does-not-cross-line-boundaries-test
  (let [read-header (deref #'nfe-archiver.plugin.download/response-header)]
    (is (= ""
           (read-header "Content-Type:\r\nX-Content-Note: text/html\r\n" "content-type")))
    (is (= "application/pdf"
           (read-header "Content-Type: application/pdf\r\n" "content-type")))))
