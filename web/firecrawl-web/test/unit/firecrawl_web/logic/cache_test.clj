(ns firecrawl-web.logic.cache-test
  (:require [clojure.test :refer [deftest is testing]]
            [firecrawl-web.logic.cache :as cache])
  (:import [java.time Instant]))

(def ^:private noon (Instant/parse "2026-03-15T12:00:00Z"))

(def ^:private rules
  {:enabled true :min-bytes 100 :max-total-bytes 1000 :keep-expired-hours 48
   :ttl-hours {:page 24 :search 1 :manual 720}
   :host-ttl-hours {"docs.example" 720 "live.docs.example" 0}})

(defn- saved-hours-ago
  "A saved page of 400 bytes, some hours old and last used when it was saved."
  [id hours]
  {:id id :kind :page :host "a.example" :bytes 400
   :saved-at (str (.minusSeconds noon (* 3600 hours)))
   :used-at (.toEpochMilli (.minusSeconds noon (* 3600 hours)))})

(deftest addresses-of-the-same-page-share-one-copy
  (let [page-id #(cache/page-id {:url % :country "US" :max-pages 20})]
    (testing "case of the host, a fragment and tracking parameters make no difference"
      (is (= 1 (count (set (map page-id ["https://a.example/x?page=2" "HTTPS://A.example/x?page=2"
                                         "https://a.example/x?page=2#part" "https://a.example/x?utm_source=b&page=2"
                                         "https://a.example/x?page=2&gclid=1&fbclid=2"])))))
      (is (= (page-id "https://a.example") (page-id "https://a.example/") (page-id "https://a.example/?utm_medium=c"))))
    (testing "path, query, port, scheme and a fragment that names a page do"
      (is (= 8 (count (set (map page-id ["https://a.example/x" "https://a.example/X" "https://a.example/x?page=2"
                                         "https://a.example:8443/x" "http://a.example/x" "https://a.example/#/x"
                                         "https://a.example/#!x" "https://a.example/"]))))))))

(deftest a-page-is-kept-apart-by-what-changes-its-text
  (is (= 5 (count (set (map cache/page-id [{:url "https://a.example/" :country "US" :max-pages 20}
                                           {:url "https://a.example/" :country "BR" :max-pages 20}
                                           {:url "https://a.example/" :country "US" :max-pages 21}
                                           {:url "https://a.example/" :country "US" :max-pages 20 :links true}
                                           {:url "https://b.example/" :country "US" :max-pages 20}])))))
  (is (re-matches #"[0-9a-f]{32}" (cache/page-id {:url "https://a.example/"}))))

(deftest the-same-question-shares-one-copy
  (let [question
        {:query "How to  brew TEA" :limit 5 :country "US" :max-characters 400 :sites ["a.example" "b.example"]}]
    (is (= (cache/search-id question)
           (cache/search-id (assoc question :source "web"))
           (cache/search-id (assoc question :query " how to brew tea" :sites ["b.example" "a.example"] :categories
                                   []))))
    (is (= 9 (count (set (map #(cache/search-id (merge question %))
                              [{} {:source "papers"} {:query "tea"} {:limit 6} {:country "JP"} {:max-characters 500}
                               {:since "2026-01-01"}
                               {:until "2026-01-01"} {:categories ["gov"]}])))))))

(deftest a-tool-result-is-kept-apart-by-its-inputs
  (is (= (cache/tool-id "a/b" {"x" 1 "y" {"p" 1 "q" 2}}) (cache/tool-id "a/b" {"y" {"q" 2 "p" 1} "x" 1})))
  (is (= 4 (count (set [(cache/tool-id "a/b" {}) (cache/tool-id "a/c" {}) (cache/tool-id "a/b" {"x" 1})
                        (cache/tool-id "a/b" {"x" "1"})])))))

(deftest a-description-that-lacks-something-is-no-copy
  (is (cache/described? {:kind :page :saved-at (str noon) :bytes 1}))
  (is (= [false false false false false false]
         (map cache/described?
              [nil 5 {} {:kind :poem :saved-at (str noon) :bytes 1}
               {:kind :page :saved-at "2026-13-45T99:00:00Z" :bytes 1}
               {:kind :page :saved-at (str noon)}]))))

(deftest a-copy-expires-by-its-kind-or-its-site
  (let [expired-after (fn [entry]
                        (mapv #(cache/expired? rules (merge (saved-hours-ago "x" %) entry) noon) [0 1 23 24 719 720]))]
    (is (= [false false false true true true] (expired-after {})))
    (is (= [false true true true true true] (expired-after {:kind :search :host nil})))
    (testing "the closest site rule wins, and only for pages"
      (is (= [false false false false false true] (expired-after {:host "www.docs.example"})))
      (is (= [true true true true true true] (expired-after {:host "live.docs.example"})))
      (is (= [false true true true true true] (expired-after {:kind :search :host "docs.example"}))))))

(deftest a-manual-stands-for-the-pages-under-its-address
  (let [manuals
        [{:id "site" :kind :manual :about "https://a.example/"}
         {:id "docs" :kind :manual :about "https://a.example/docs"}
         {:id "other" :kind :manual :about "https://b.example/"}
         {:id "page" :kind :page :about "https://a.example/docs"}]
        ids #(cache/manual-ids manuals % nil)]
    (is (= ["docs" "site"] (ids "https://a.example/docs/x") (ids "https://A.example/docs/")
           (ids "https://a.example/docs")))
    (is (= ["site"] (ids "https://a.example/docs-old") (ids "https://a.example")))
    (is (= [] (ids "https://c.example/")))
    (testing "of the country asked for, or of any when none is"
      (let [by-country [{:id "us" :kind :manual :about "https://a.example/" :country "US"}
                        {:id "jp" :kind :manual :about "https://a.example/" :country "JP"}]]
        (is (= [["us" "jp"] ["us"] ["jp"] []]
               (map #(cache/manual-ids by-country "https://a.example/x" %) [nil "US" "JP" "BR"])))))
    (is (not= (cache/manual-id "https://a.example/docs" "US") (cache/page-id {:url "https://a.example/docs"})))
    (is (= (cache/manual-id "https://a.example/docs" "US") (cache/manual-id "https://a.example/docs/" "US")))
    (is (not= (cache/manual-id "https://a.example/docs" "US") (cache/manual-id "https://a.example/docs" "JP")))))

(deftest a-manual-of-one-version-does-not-stand-for-another
  (let [manuals [{:id "plain" :kind :manual :about "https://a.example/docs"}
                 {:id "second" :kind :manual :about "https://a.example/docs?v=2"}]]
    (is (= [["plain"] ["second"] [] ["plain"]]
           (map #(cache/manual-ids manuals % nil)
                ["https://a.example/docs/x" "https://a.example/docs?v=2" "https://a.example/docs?v=1"
                 "https://a.example/docs?utm_source=y"])))))

(deftest the-search-that-found-a-page-tells-what-it-was-wanted-for
  (let [found (fn [about hours & addresses]
                {:kind :search :about about :saved-at (str (.minusSeconds noon (* 3600 hours)))
                 :results (map #(hash-map :url %) addresses)})
        question #(cache/question-behind rules % "https://a.example/x" noon)]
    (is (= "tea"
           (question [(found "leaves" 0 "https://b.example/" nil "https://b.example/a|b" "not an address")
                      (found "tea" 0 "https://b.example/" "https://A.example/x#part")
                      (found "older" 0 "https://a.example/x")])))
    (is (= [nil nil nil] (map question [[] [(found "tea" 1 "https://a.example/x")]
                                        [{:kind :page :about "https://a.example/x" :saved-at (str noon)}]])))))

(deftest only-long-pages-and-searches-are-saved
  (is (= [false true true false false false true]
         (map (fn [[changes entry]] (cache/worth-saving? (merge rules changes) entry))
              [[{} {:kind :page :host "a.example" :bytes 99}]
               [{} {:kind :page :host "a.example" :bytes 100}]
               [{} {:kind :search :bytes 1}]
               [{:enabled false} {:kind :search :bytes 1}]
               [{:ttl-hours {:page 24 :search 0}} {:kind :search :bytes 1}]
               [{} {:kind :page :host "live.docs.example" :bytes 100}]
               [{} {:kind :manual :host "a.example" :bytes 1}]]))))

(deftest an-old-copy-helps-when-the-provider-cannot-and-not-when-the-page-is-gone
  (is (= [true true true true true true true true true false false false]
         (map cache/old-copy-may-help?
              [:monthly-limit :credit-floor :ledger-unavailable :api-key-unavailable :rate-limited
               :provider-refused :provider-unreachable :unexpected-answer :no-free-slot
               :page-error :empty-page :excluded-site]))))

(deftest copies-go-when-long-expired-or-when-there-is-no-room
  (testing "long expired ones always"
    (is (= ["old"] (cache/ids-to-remove rules [(saved-hours-ago "old" 72) (saved-hours-ago "new" 71)] noon))))
  (testing "then expired ones, then the least recently used, only until the rest fits"
    (let [entries [(saved-hours-ago "a" 3) (saved-hours-ago "b" 2) (saved-hours-ago "expired" 25)]]
      (is (= ["expired"] (cache/ids-to-remove rules entries noon)))
      (is (= ["expired" "a"] (cache/ids-to-remove (assoc rules :max-total-bytes 799) entries noon)))
      (is (= ["expired"] (cache/ids-to-remove (assoc rules :max-total-bytes 800) entries noon)))
      (is (= [] (cache/ids-to-remove (assoc rules :max-total-bytes 1200) entries noon))))))
