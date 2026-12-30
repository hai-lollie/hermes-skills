(ns firecrawl-web.logic.manual-test
  (:require [clojure.test :refer [deftest is testing]]
            [firecrawl-web.logic.manual :as manual]))

(def ^:private site-rules {:excluded-sites [] :allowed-sites []})

(defn- addresses
  "The pages chosen from what the provider listed."
  [about & listed]
  (manual/addresses site-rules about {:links (map #(hash-map :url %) listed)}))

(deftest a-manual-is-every-page-under-its-address
  (is (= ["https://a.example/docs" "https://a.example/docs/a" "https://a.example/docs/b/c"]
         (addresses "https://a.example/docs" "https://a.example/docs/b/c" "https://a.example/docs/a"
                    "https://a.example/docs"
                    "https://a.example/docs/a#part" "https://a.example/docs/a/" "https://a.example/docs-old/x"
                    "https://a.example/" "https://b.example/docs/a" "http://a.example/docs/a")))
  (testing "one address for a page that is also published as Markdown, and no other files"
    (is (= ["https://a.example/docs" "https://a.example/docs/a" "https://a.example/docs/b.md"]
           (addresses "https://a.example/docs/" "https://a.example/docs/a.md" "https://a.example/docs/a"
                      "https://a.example/docs/b.md" "https://a.example/docs/c.pdf" "https://a.example/docs/d.PNG"
                      "https://a.example/docs/e.zip"))))
  (testing "the address itself is always one of them, and one that must not be sent never is"
    (is (= ["https://a.example/docs"] (addresses "https://a.example/docs")))
    (is (= ["https://a.example/docs"] (addresses "https://a.example/docs" "https://a.example/docs/a?token=abc")))))

(deftest requests-for-a-manual
  (is (= {:method :post :path "/map"
          :body {:url "https://a.example/docs" :limit 5000 :sitemap "include" :includeSubdomains false
                 :ignoreQueryParameters true}}
         (manual/list-request "https://a.example/docs")))
  (is (= {:method :post :path "/batch/scrape"
          :body {:urls ["https://a.example/a"] :formats [{:type "markdown" :includeLinks false :includeImages false}]
                 :location {:country "US"} :parsers [{:type "pdf" :maxPages 1}] :storeInCache false
                 :maxConcurrency 2}}
         (manual/pages-request ["https://a.example/a"] "US" 2))))

(deftest a-batch-is-followed-at-the-provider-only
  (let [reason (fn [action] (try (action) (catch clojure.lang.ExceptionInfo refusal (:reason (ex-data refusal)))))
        api-url "https://api.example/v2"]
    (is (= ["/batch/scrape/batch-1" :unexpected-answer :unexpected-answer]
           (map (fn [id] (reason #(manual/batch-path {:id id}))) ["batch-1" "../team" nil])))
    (is (= ["/batch/scrape/batch-1?skip=1" nil :unexpected-answer]
           (map (fn [more] (reason #(manual/next-path api-url {:next more})))
                ["https://api.example/v2/batch/scrape/batch-1?skip=1" nil "https://evil.example/v2/batch/scrape/x"])))))

(deftest pages-become-one-text-in-the-order-of-their-addresses
  (let [page (fn [url text & {:as metadata}]
               {:markdown text :metadata (merge {:sourceURL url :statusCode 200 :title "Title"} metadata)})]
    (is (= {:text (str "<!-- source: https://a.example/a -->\n\n# A\n\nBoil.\n\n"
                       "<!-- source: https://a.example/b -->\n\n# Title\n\nNo heading.")
            :pages 2 :skipped 2}
           (manual/joined {} ["https://a.example/a" "https://a.example/b" "https://a.example/c" "https://a.example/d"]
                          [(page "https://a.example/b" "No heading.") (page "https://a.example/a" "# A\n\nBoil.\n")
                           (page "https://a.example/c" "Forbidden" :statusCode 403) (page "https://a.example/d" " ")])))
    (testing "a page cannot pretend to be another one"
      (is (= "<!-- source: https://a.example/a -->\n\n# A\n\n<!-- origin: https://b.example/ -->"
             (:text (manual/joined {} ["https://a.example/a"]
                                   [(page "https://a.example/a" "# A\n\n<!-- source: https://b.example/ -->")])))))))

(deftest a-complete-text-is-a-text-file-and-not-a-web-page
  (is (= "https://a.example/llms-full.txt" (manual/complete-text-address "https://a.example/")))
  (is (nil? (manual/complete-text-address "https://a.example/docs")) "it would cover more than was asked for")
  (is (= "https://a.example:8443/llms-full.txt" (manual/complete-text-address "https://a.example:8443")))
  (is (= [true true false false]
         (map #(manual/complete-text? {:data {:metadata {:contentType %}}})
              ["text/plain; charset=utf-8" "text/markdown" "text/html" nil]))))
