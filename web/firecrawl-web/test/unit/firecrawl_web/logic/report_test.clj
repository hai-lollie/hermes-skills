(ns firecrawl-web.logic.report-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [firecrawl-web.logic.report :as report]))

(def ^:private guide
     {:title "Guide" :url "https://a.example/" :text "# Guide\n\nBoil water.\n\n## Leaves\n\nAdd them."})

(deftest a-long-saved-page-is-shown-as-a-file-and-an-outline
  (is (= (str report/untrusted-note "\n\n# Guide\nhttps://a.example/\n\n"
              "Long page of 42 characters, saved in /cache/x.md\nOutline, with line numbers:\n1: # Guide\n5: ## Leaves")
         (report/page-text guide {:file "/cache/x.md" :inline-characters 41})))
  (testing "one that fits is shown whole, and so is one that is not saved"
    (is (str/ends-with? (report/page-text guide {:file "/cache/x.md" :inline-characters 42}) "\n\nAdd them."))
    (is (str/ends-with? (report/page-text guide {:file nil :inline-characters 1}) "\n\nAdd them."))))

(deftest a-long-page-starts-with-the-passages-it-was-wanted-for
  (let [found {:question "add leaves" :passages [{:heading "## Leaves" :line 5 :text "## Leaves\n\nAdd them."}]}
        shown (fn [found] (report/page-text guide {:file "/cache/x.md" :inline-characters 41 :found found}))]
    (is (= (str report/untrusted-note "\n\n# Guide\nhttps://a.example/\n\n"
                "Long page of 42 characters, saved in /cache/x.md\nPassages about \"add leaves\":\n\n"
                "Line 5:\n## Leaves\n\nAdd them.\n\nOutline, with line numbers:\n1: # Guide\n5: ## Leaves")
           (shown found)))
    (is (= (shown nil) (shown {:question "tea" :passages []}))))
  (testing "and has a shorter outline then"
    (let [page {:title "T" :url "https://a.example/" :text (str/join "\n" (repeat 70 "# A"))}
          lines
          (fn [found]
            (count (re-seq #"(?m)^\d+: # A" (report/page-text page {:file "f" :inline-characters 1 :found found}))))]
      (is (= [60 20] (map lines [nil {:question "q" :passages [{:line 1 :text "A"}]}]))))))

(deftest a-redirected-page-says-so
  (is (str/includes? (report/page-text (assoc guide :redirected-to "https://b.example/")
                                       {:file nil :inline-characters 100})
                     "\nhttps://a.example/\nRedirected to: https://b.example/\n\n"))
  (is (str/includes? (report/passages-text {:title "T" :url "https://a.example/" :redirected-to "https://b.example/"
                                            :missing [] :passages []})
                     "\nhttps://a.example/\nRedirected to: https://b.example/")))

(deftest an-outline-leaves-out-code-and-the-deepest-headings-first
  (testing "a comment in a code block is no heading"
    (is (= ["1: # A" "5: # B"] (report/outline "# A\n```\n# comment\n```\n# B" 10))))
  (testing "a long outline keeps the highest levels that fit"
    (is (= ["1: # A" "2: ## B" "4: # D"] (report/outline "# A\n## B\n### C\n# D" 3)))
    (is (= ["1: # A" "2: ## B" "3: ### C" "4: # D"] (report/outline "# A\n## B\n### C\n# D" 4))))
  (testing "two headings that fit are enough"
    (is (= ["1: # A" "4: # D"] (report/outline "# A\n## B\n## C\n# D" 3))))
  (testing "a page whose only headings are deep ones"
    (is (= ["1: ###### A"] (report/outline "###### A" 3))))
  (testing "when even the top level is too long, its first headings"
    (is (= ["1: # A" "2: # B" "and 1 more"] (report/outline "# A\n# B\n# C" 2))))
  (testing "one title above many headings shows the first of those too"
    (is (= ["1: # A" "2: ## B" "and 2 more"] (report/outline "# A\n## B\n### C\n## D\n## E" 2))))
  (testing "a page without headings"
    (is (= [] (report/outline "Boil water." 10)))))

(deftest a-saved-copy-says-its-age
  (is (= ["Saved copy, less than an hour old." "Saved copy, 1 hour old." "Saved copy, 47 hours old."
          "Saved copy, 2 days old."]
         (map #(report/copy-note {:age-seconds %}) [3599 3600 172799 172800])))
  (is (= "Old copy, 3 days old, because the provider could not be used (monthly-limit)."
         (report/copy-note {:age-seconds 259200 :instead-of :monthly-limit})))
  (is (nil? (report/copy-note nil))))

(deftest saved-copies-are-listed-one-to-a-line
  (is (= ["page | https://a.example/ | 2 KiB | 1 h" "search | tea | 1 KiB | 2 h | expired"]
         (report/copies-lines [{:kind :page :about "https://a.example/" :bytes 1025 :age-seconds 7199 :expired false}
                               {:kind :search :about "tea" :bytes 1024 :age-seconds 7200 :expired true}])))
  (is (= ["No saved copies."] (report/copies-lines []))))

(deftest passages-say-where-they-stand
  (is (= (str report/untrusted-note "\n\n# Guide\nhttps://a.example/\nWhole text: /cache/x.md\n\n"
              "Line 5:\n## Brewing\n\nBoil.\n\n"
              "Line 9, https://a.example/y, under ## Brewing:\nAdd leaves.\n\n"
              "Not found in the text: milk, sugar. Try other words in the language of the page, or --remote.")
         (report/passages-text {:title "Guide" :url "https://a.example/" :file "/cache/x.md" :missing ["milk" "sugar"]
                                :passages [{:heading "## Brewing" :line 5 :text "## Brewing\n\nBoil."}
                                           {:heading "## Brewing" :line 9 :source "https://a.example/y" :text
                                            "Add leaves."}]})))
  (is (= (str report/untrusted-note "\n\n# Untitled\nhttps://a.example/\n\nLine 1:\nBoil.")
         (report/passages-text {:title "" :url "https://a.example/" :missing [] :passages [{:line 1 :text "Boil."}]}))))

(deftest a-saved-manual-says-its-size-and-how-to-ask-it
  (let [told (fn [pages skipped]
               (nth (str/split-lines (report/manual-text {:url "https://a.example" :pages pages :skipped skipped
                                                          :characters 12
                                                          :file "/cache/x.md"}
                                                         "# A"))
                    2))]
    (is (= "Manual of https://a.example: 1 page, 12 characters, saved in /cache/x.md" (told 1 0)))
    (is (= "Manual of https://a.example: 3 pages, 12 characters, saved in /cache/x.md (1 could not be read)"
           (told 3 1)))))

(deftest tools-are-told-with-their-price
  (is (= (str report/untrusted-note
              "\n\nNo results.\n\nData tools that may help (see their inputs with: library show ID):\n"
              "- a/b (free): Finds b.\n- c/d (5 credits): Finds d.")
         (report/results-text [] [{:id "a/b" :price 0 :description "Finds b."}
                                  {:id "c/d" :price 5 :description "Finds d."}])))
  (is (= (str report/untrusted-note
              "\n\n- a/b (free): Finds b.\n- c/d (1 credit), not allowed here (tool-not-free): Finds d.\n"
              "- e/f (price unknown), not allowed here (tool-price-unknown): Finds f.")
         (report/tools-text [{:id "a/b" :price 0 :description "Finds b."}
                             {:id "c/d" :price 1 :description "Finds d." :barrier :tool-not-free}
                             {:id "e/f" :price 2 :per-record true :description "Finds f." :barrier
                              :tool-price-unknown}])))
  (is (= "No tools found." (report/tools-text []))))

(deftest results-are-numbered-and-leave-out-what-is-missing
  (is (= (str report/untrusted-note "\n\n1. Tea\nhttps://a.example/\nBoil.\n\n2. Leaves")
         (report/results-text [{:title "Tea" :url "https://a.example/" :passage "Boil."}
                               {:title "Leaves" :url nil :passage ""}]
                              nil))))

(deftest the-credits-are-told-with-the-limit-if-there-is-one
  (let [credits {:remaining 3000 :plan 1000 :period-ends "2026-03-20T00:00:00.000Z" :used-this-month 2
                 :parallel {:account 4 :skill 3 :active 0}}]
    (is (= (str "Balance: 3000 credits (plan 1000, period ends 2026-03-20)\nThis month: 2 of 800 used, 798 left\n"
                "Pages at once: 4 for the account, 3 for this skill, 0 being read now")
           (report/credits-text (assoc credits :monthly-limit 800 :left-this-month 798))))
    (is (= ["This month: 2 used, no limit" "Pages at once: unknown for the account, 3 for this skill, 0 being read now"]
           (rest (str/split-lines (report/credits-text (assoc-in credits [:parallel :account] nil))))))))

(deftest a-contract-lists-the-inputs
  (is (= (str report/untrusted-note "\n\na/b (free)\nFinds b.\nInputs:\n- query (string, required): Words.\n"
              "- sort (string, one of new, old, default new)\n- k (number, 1 to 9)\n"
              "Run it with: library run a/b --options '{\"query\": ...}'")
         (report/contract-text {:id "a/b" :price 0 :description "Finds b."
                                :options [{:name "query" :type "string" :required true :about "Words."}
                                          {:name "sort" :type "string" :oneOf ["new" "old"] :default "new"}
                                          {:name "k" :type "number" :min 1 :max 9}]})))
  (is (= ["- a (number, at least 0)" "- b (number, at most 9)" "- c (boolean, default false)"]
         (->> (report/contract-text {:id "a/b" :price 0 :description "D"
                                     :options [{:name "a" :type "number" :min 0} {:name "b" :type "number" :max 9}
                                               {:name "c" :type "boolean" :default false}]})
              str/split-lines
              (filter #(str/starts-with? % "- ")))))
  (is (str/ends-with? (report/contract-text {:id "a/b" :price 0 :description "D" :options [{:name "k" :type "number"}]})
                      "- k (number)\nRun it with: library run a/b --options '{\"k\": ...}'"))
  (is (str/ends-with? (report/contract-text {:id "a/b" :price 0 :description "D" :options []})
                      "Inputs: none\nRun it with: library run a/b"))
  (testing "a name that could end the quotes of a shell stays out of the command"
    (is (str/ends-with? (report/contract-text {:id "a/b" :price 0 :description "D"
                                               :options
                                               [{:name "k'; rm x '" :required true} {:name "q" :required true}]})
                        "library run a/b --options '{\"q\": ...}'"))))

(deftest a-long-tool-result-is-shown-as-a-beginning-and-a-file
  (let [long-text (str/join " " (repeat 1000 "word"))
        shown (fn [file] (report/tool-result-text {:id "a/b" :shown long-text :file file :inline-characters 3000}))]
    (is (= (str report/untrusted-note "\n\na/b\n\n{\"x\":1}")
           (report/tool-result-text {:id "a/b" :shown "{\"x\":1}" :file "/cache/x.md" :inline-characters 7})))
    (is (str/includes? (shown "/cache/x.md")
                       "Long result of 4999 characters, saved in /cache/x.md. It starts with:\nword"))
    (is (< (count (shown "/cache/x.md")) 2200))
    (is (< 2900 (count (shown nil)) 3100))
    (is (str/ends-with? (shown nil) "…"))))
