(ns firecrawl-web.logic.text-test
  (:require [clojure.test :refer [deftest is]]
            [firecrawl-web.logic.text :as text]))

(deftest json-keeps-letters-and-slashes-as-they-are
  (is (= "{\"url\":\"https://a.example/chá\",\"kind\":\"page\"}"
         (text/as-json {:url "https://a.example/chá" :kind :page})))
  (is (= "{\n  \"url\": \"https://a.example/chá\"\n}" (text/as-indented-json {:url "https://a.example/chá"}))))
