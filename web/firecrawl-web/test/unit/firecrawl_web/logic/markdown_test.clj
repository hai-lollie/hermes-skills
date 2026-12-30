(ns firecrawl-web.logic.markdown-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [firecrawl-web.logic.markdown :as markdown]))

(deftest lines-know-their-number-heading-level-and-page
  (is (= [[1 "a" nil nil] [2 "## b" 2 nil] [3 "```" nil nil] [4 "# c" nil nil] [5 "```" nil nil] [6 "# d" 1 nil]]
         (map (juxt :number :line :level :source) (markdown/lines "a\n## b\n```\n# c\n```\n# d"))))
  (testing "a new page ends a code block that the page before left open"
    (is (= [[nil false] ["https://a.example/" true] ["https://a.example/" false]]
           (map (juxt :source :starts-page?) (markdown/lines "```\n<!-- source: https://a.example/ -->\n# x"))))
    (is (= 1 (:level (last (markdown/lines "```\n<!-- source: https://a.example/ -->\n# x")))))))

(deftest a-code-block-ends-only-at-a-line-like-the-one-that-opened-it
  (let [headings (fn [& lines] (keep #(when (:level %) (:line %)) (markdown/lines (str/join "\n" lines))))]
    (testing "with the same sign, at least as often, and nothing after it"
      (is (= ["# out"] (headings "````clojure" "```" "# in" "```" "````" "# out")))
      (is (= ["# out"] (headings "~~~" "```" "# in" "~~~ x" "# in" "~~~~  " "# out"))))
    (testing "and at most three places further to the right"
      (is (= ["# out"] (headings "```" "    ```" "# in" "   ```" "# out")))
      (is (= ["# out"] (headings "    ```" "        ```" "# in" "       ```" "# out"))))
    (testing "and signs that open and close on one line start none"
      (is (= ["# out"] (headings "```tea```" "# out"))))))
