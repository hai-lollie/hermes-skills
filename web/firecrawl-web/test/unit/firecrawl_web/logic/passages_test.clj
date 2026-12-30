(ns firecrawl-web.logic.passages-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [firecrawl-web.logic.passages :as passages]))

(def ^:private guide
  (str/join "\n" ["# Tea" "" "Tea is a drink." ""
                  "## Brewing" "" "Boil the water, then add the leaves." ""
                  "## Storing" "" "Keep the leaves dry." "" "```" "# not a heading" "store --dry" "```"]))

(defn- found
  "The headings and lines of the passages for a question."
  [text question]
  (mapv (juxt :heading :line) (:passages (passages/answering text question 2000))))

(deftest the-passage-that-holds-the-words-comes-first
  (is (= [["## Brewing" 5]] (found guide "How do I boil water?")))
  (is (= {:heading "## Brewing" :line 5 :text "## Brewing\n\nBoil the water, then add the leaves."}
         (dissoc (first (:passages (passages/answering guide "boil water" 2000))) :source)))
  (testing "words that differ in case, accents, plural or punctuation"
    (is (= [["## Água" 1]] (found "## Água\n\nFerver\n\n## Chá\n\nFolhas" "AGUA")))
    (is (= [["## A" 1]] (found "## A\n\nRuns with `:parallel-task`\n\n## B\n\nNothing" "parallel tasks")))
    (is (= [["## A" 1]] (found "## A\n\nThe library\n\n## B\n\nNothing" "libraries"))))
  (testing "a comment in a code block belongs to the passage around it"
    (is (= [["## Storing" 9]] (found guide "store dry")))))

(deftest what-was-not-found-is-said
  (is (= {:passages [] :missing ["coffee"]} (passages/answering guide "coffee" 2000)))
  (is (= ["coffee" "boiled"] (:missing (passages/answering guide "Is there coffee with boiled water?" 2000)))))

(deftest a-question-of-only-small-words-still-looks-for-them
  (is (= ["## B"] (map :heading (:passages (passages/answering "## A\n\nx\n\n## B\n\nto be" "to be" 2000))))))

(deftest passages-stay-within-the-size-asked-for
  (let [long-text (str "## A\n\n" (str/join "\n\n" (repeat 40 (str "leaf " (str/join " " (repeat 30 "word"))))))
        texts (fn [size] (map :text (:passages (passages/answering long-text "leaf" size))))]
    (is (<= 300 (reduce + (map count (texts 500))) 500))
    (is (<= 1500 (reduce + (map count (texts 2000))) 2000))
    (testing "and each says when it was cut"
      (is (str/ends-with? (first (texts 500)) "…")))))

(deftest the-same-passage-is-given-once
  (is (= [["## A" 1]] (found "## A\n\nboil water\n\n## B\n\ndry\n\n## A\n\nboil water" "boil"))))

(deftest weak-matches-are-left-out
  (let [text (str "## A\n\nparallel parallel tasks run in parallel\n\n## B\n\n"
                  (str/join " " (repeat 200 "other")) " parallel")]
    (is (= [["## A" 1]] (found text "parallel tasks")))))

(deftest passages-of-a-manual-name-their-page
  (let [manual
        (str "<!-- source: https://a.example/x -->\n\n# X\n\nboil water\n\n"
             "<!-- source: https://a.example/y -->\n\n# Y\n\nboil water")]
    (is (= #{["https://a.example/x" "# X" 3] ["https://a.example/y" "# Y" 9]}
           (set (map (juxt :source :heading :line) (:passages (passages/answering manual "boil water" 2000))))))
    (testing "and can be limited to one page"
      (is (= ["https://a.example/y"]
             (map :source
                  (:passages (passages/answering (passages/of-page manual "https://a.example/y") "boil" 2000)))))
      (is (= [9]
             (map :line (:passages (passages/answering (passages/of-page manual "https://a.example/y") "boil" 2000))))
          "lines are still those of the whole manual")
      (is (nil? (passages/of-page manual "https://a.example/z"))))))

(defn- leaves
  "A line of so many characters that repeats one word."
  [size]
  (subs (str/join (repeat size "leaf ")) 0 size))

(defn- lines-found
  "The lines at which the passages about leaves start, in the order of the text."
  [& lines]
  (sort (map :line (:passages (passages/answering (str/join "\n" lines) "leaf" 20000)))))

(deftest a-long-section-is-split-where-a-reader-would
  (testing "at the first empty line from 800 characters on"
    (is (= [1 4] (lines-found "## A" (leaves 796) "" (leaves 100))))
    (is (= [1] (lines-found "## A" (leaves 795) "" (leaves 100)))))
  (testing "and in any case from 1200 characters on"
    (is (= [1 3] (lines-found "## A" (leaves 1196) (leaves 100))))
    (is (= [1] (lines-found "## A" (leaves 1195) (leaves 100)))))
  (testing "each piece is measured anew"
    (is (= [1 4] (lines-found "## A" (leaves 796) "" (leaves 799) "" (leaves 100))))
    (is (= [1 4 6] (lines-found "## A" (leaves 796) "" (leaves 800) "" (leaves 100))))
    (is (= [1 3] (lines-found "## A" (leaves 1196) (leaves 799) "" (leaves 100))))
    (is (= [1 3 5] (lines-found "## A" (leaves 1196) (leaves 800) "" (leaves 100))))))

(defn- order
  "The headings of the passages found, the best first."
  [question & sections]
  (map :heading (:passages (passages/answering (str/join "\n\n" sections) question 20000))))

(deftest the-better-match-comes-first
  (testing "a rare word counts more than a common one"
    (is (= "## C" (first (order "water leaf" "## A\n\nwater one" "## B\n\nwater two" "## C\n\nleaf three")))))
  (testing "a word said more often counts more"
    (is (= ["## B" "## A"] (order "leaf" "## A\n\nleaf one" "## B\n\nleaf leaf"))))
  (testing "two of the words are better than one"
    (is (= "## B" (first (order "boil leaf" "## A\n\nboil one two" "## B\n\nboil leaf two" "## C\n\nleaf one two")))))
  (testing "half as good as the best is still shown, and less is not"
    (let [with-more-words #(order "leaf" "## A\n\nleaf" (str "## B\n\nleaf " (str/join " " (range %))))]
      (is (= ["## A" "## B"] (with-more-words 12)))
      (is (= ["## A"] (with-more-words 13))))))

(deftest another-passage-is-added-while-there-is-room-for-a-useful-one
  (let [text "## A\n\nleaf leaf\n\n## B\n\nleaf one"]
    (is (= ["## A" "## B"] (map :heading (:passages (passages/answering text "leaf" 215)))))
    (is (= ["## A"] (map :heading (:passages (passages/answering text "leaf" 214)))))))

(deftest a-passage-of-a-manual-leaves-out-the-line-that-names-its-page
  (is (= [{:source "https://a.example/" :heading nil :line 3 :text "boil water"}]
         (:passages (passages/answering "<!-- source: https://a.example/ -->\n\nboil water\n" "boil" 2000)))))

(deftest the-end-of-an-address-can-ask-for-a-part-of-its-page
  (is (= ["GUC AUTOVACUUM SCALE FACTOR" "how to run tasks" "água fria"]
         (map passages/asked-in
              ["https://a.example/x#GUC-AUTOVACUUM_SCALE-FACTOR" "https://a.example/#how%20to+run.tasks"
                                 "https://a.example/#%C3%A1gua-fria"])))
  (is (= [nil nil nil nil nil]
         (map passages/asked-in
              ["https://a.example/x" "https://a.example/x#" "https://a.example/#/route" "https://a.example/#!x"
                                 "https://a.example/#--"]))))
