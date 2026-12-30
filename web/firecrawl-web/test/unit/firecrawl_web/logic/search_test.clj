(ns firecrawl-web.logic.search-test
  (:require [clojure.test :refer [deftest is testing]]
            [firecrawl-web.logic.search :as search]))

(deftest a-search-asks-only-for-short-passages
  (testing "a plain search"
    (is (= {:method :post
            :path "/search"
            :body {:query "how to brew tea" :limit 5 :country "US" :highlights {:maxCharacters 400}}}
           (search/request {:query "how to brew tea" :limit 5 :country "US" :max-characters 400}))))
  (testing "a search narrowed by dates, sites and categories"
    (is (= {:query "tea" :limit 10 :country "JP" :highlights {:maxCharacters 200}
            :date {:from "2026-01-01" :to "2026-01-31"}
            :includeDomains ["site.example"]
            :categories ["research"]}
           (:body (search/request {:query "tea" :limit 10 :country "JP" :max-characters 200
                                   :since "2026-01-01" :until "2026-01-31"
                                   :sites ["site.example"] :categories ["research"]})))))
  (testing "one date alone, and empty lists"
    (is (= {:from "2026-01-01"} (get-in (search/request {:query "tea" :since "2026-01-01"}) [:body :date])))
    (is (= {:to "2026-01-31"} (get-in (search/request {:query "tea" :until "2026-01-31"}) [:body :date])))
    (is (= #{:query :highlights :limit :country}
           (set (keys (:body (search/request {:query "tea" :sites [] :categories []}))))))))

(deftest a-search-costs-two-credits-for-every-ten-results
  (is (= [2 2 2 4 4 20]
         (map #(search/most-credits {:limit %}) [1 5 10 11 20 100]))))

(deftest findings-keep-what-a-reader-needs
  (testing "title, address and passage, with loose spacing removed"
    (is (= [{:title "Tea" :url "https://a.example/" :passage "Boil water.\nAdd leaves."}
            {:title "More tea" :url "https://b.example/" :passage ""}]
           (search/findings {:data {:web [{:title " Tea " :url "https://a.example/" :position 1
                                           :description "Boil   water.\n\n\n  Add leaves.  "}
                                          {:title "More tea" :url "https://b.example/" :position 2}]}}
                            400))))
  (testing "a passage longer than asked for is cut at a word, and says so"
    (is (= ["one two …"]
           (map :passage (search/findings {:data {:web [{:title "T" :url "https://a.example/"
                                                         :description "one two three"}]}}
                                          9)))))
  (testing "an entry without an address, or an answer without results, gives nothing"
    (is (= [] (search/findings {:data {:web [{:title "No address"}]}} 400)))
    (is (= [] (search/findings {:data {}} 400)))))

(deftest a-long-passage-is-cut-wherever-its-last-whole-word-ends
  (let [passage (fn [text limit]
                  (:passage (first (search/findings {:data {:web [{:url "https://a.example/" :description text}]}}
                                                    limit))))]
    (testing "text that fits stays whole"
      (is (= "one two" (passage "one two" 7))))
    (testing "a line end counts as the end of a word"
      (is (= "one\ntwo …" (passage "one\ntwo\nthree" 10))))
    (testing "one word longer than the limit is cut inside"
      (is (= "abcdefgh …" (passage "abcdefghijklmnop" 10))))))

(deftest the-real-cost-is-the-one-the-provider-reports
  (is (= 2 (search/credits-used {:creditsUsed 2})))
  (is (= 0 (search/credits-used {:creditsUsed 0})))
  (is (nil? (search/credits-used {})))
  (is (nil? (search/credits-used {:creditsUsed "2"}))))

(deftest a-search-can-ask-for-data-tools-and-papers-too
  (is (= {:sources ["web" "alexandria"] :toolDetail "summary" :domainTools false}
         (select-keys (:body (search/request {:query "tea" :with-tools true})) [:sources :toolDetail :domainTools])))
  (is (= [["papers"] nil]
         (map #(get-in (search/request {:query "tea" :source % :with-tools (= "papers" %)}) [:body :sources])
              ["papers" nil]))))

(deftest papers-are-findings-with-a-link-to-their-source
  (let [link
        (fn [paper] (:url (first (search/papers {:data {:papers [(merge {:title "T" :abstract "A"} paper)]}} 400))))]
    (is (= [{:title "Tea" :url "https://doi.org/10.1/x" :passage "Boil water."}]
           (search/papers {:data
                           {:papers [{:title " Tea" :abstract "Boil  water." :ids {:doi ["10.1/x"] :pmid ["7"]}}]}}
                          400)))
    (is (= ["https://arxiv.org/abs/2404.1" "https://pubmed.ncbi.nlm.nih.gov/7/"
            "https://pmc.ncbi.nlm.nih.gov/articles/PMC7/" nil]
           (map link [{:ids {:arxiv ["2404.1"]}} {:ids {:pmid ["7"]}} {:ids {:pmcid ["PMC7"]}} {:ids {:other ["7"]}}])))
    (is (= [] (search/papers {:data {}} 400)))
    (is (= ["one two …"] (map :passage (search/papers {:data {:papers [{:title "T" :abstract "one two three"}]}} 9))))))

(deftest one-site-named-in-the-words-narrows-the-search
  (let [narrowed (fn [query & {:as more}] (select-keys (search/narrowed (merge {:query query} more)) [:query :sites]))]
    (is (= {:query "boil water" :sites ["docs.a.example"]}
           (narrowed "site:docs.a.example boil water") (narrowed "boil water site:Docs.A.example")
           (narrowed "boil site:docs.a.example water")))
    (is (= {:query (str "tea site:" (apply str (repeat 50000 "a.")) "example")}
           (narrowed (str "tea site:" (apply str (repeat 50000 "a.")) "example"))))
    (testing "anything else stays as it was written"
      (is (= [{:query "tea -site:a.example"} {:query "tea site:a.example/docs"} {:query "tea site:gov"}
              {:query "site:a.example"} {:query "tea site:a.example site:b.example"} {:query "website:a.example tea"}]
             (map narrowed ["tea -site:a.example" "tea site:a.example/docs" "tea site:gov" "site:a.example"
                            "tea site:a.example site:b.example" "website:a.example tea"])))
      (is (= {:query "tea site:a.example" :sites ["b.example"]} (narrowed "tea site:a.example" :sites ["b.example"])))
      (is (= {:query "tea site:a.example"} (narrowed "tea site:a.example" :source "papers"))))))

(deftest passages-of-a-manual-look-like-findings
  (is (= [{:title "Brewing" :url "https://a.example/brew" :passage "Boil water."}
          {:title "" :url "https://a.example" :passage "one two …"}]
         (search/from-passages "https://a.example"
                               [{:heading "## Brewing" :source "https://a.example/brew" :text "Boil  water."}
                                {:text "one two three four five"} {:heading "# C" :text "Left out."}]
                               2 11))))
