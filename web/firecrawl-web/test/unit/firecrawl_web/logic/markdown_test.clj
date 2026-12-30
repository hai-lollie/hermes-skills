(ns firecrawl-web.logic.markdown-test
  (:require [clojure.test :refer [deftest is testing]]
            [firecrawl-web.logic.markdown :as markdown]))

(deftest lines-know-their-number-heading-level-and-page
  (is (= [[1 "a" nil nil] [2 "## b" 2 nil] [3 "```" nil nil] [4 "# c" nil nil] [5 "```" nil nil] [6 "# d" 1 nil]]
         (map (juxt :number :line :level :source) (markdown/lines "a\n## b\n```\n# c\n```\n# d"))))
  (testing "a new page ends a code block that the page before left open"
    (is (= [[nil false] ["https://a.example/" true] ["https://a.example/" false]]
           (map (juxt :source :starts-page?) (markdown/lines "```\n<!-- source: https://a.example/ -->\n# x"))))
    (is (= 1 (:level (last (markdown/lines "```\n<!-- source: https://a.example/ -->\n# x")))))))
