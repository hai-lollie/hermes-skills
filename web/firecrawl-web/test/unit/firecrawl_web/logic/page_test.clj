(ns firecrawl-web.logic.page-test
  (:require [clojure.test :refer [deftest is testing]]
            [firecrawl-web.logic.page :as page]))

(deftest a-page-is-asked-for-as-text-without-links-or-images
  (testing "a plain read, kept out of the provider's shared cache"
    (is (= {:method :post
            :path "/scrape"
            :body {:url "https://site.example/guide"
                   :formats [{:type "markdown" :includeLinks false :includeImages false}]
                   :location {:country "US"}
                   :parsers [{:type "pdf" :maxPages 20}]
                   :storeInCache false}}
           (page/request {:url "https://site.example/guide" :country "US" :max-pages 20}))))
  (testing "links on request"
    (is (= [{:type "markdown" :includeLinks true :includeImages false}]
           (get-in (page/request {:url "https://site.example/" :links true}) [:body :formats]))))
  (testing "a fresh read refuses an older copy of the provider"
    (is (= 0 (get-in (page/request {:url "https://site.example/" :fresh true}) [:body :maxAge])))))

(deftest a-page-costs-at-most-one-credit-for-each-document-page
  (is (= 20 (page/most-credits {:max-pages 20}))))

(deftest a-site-with-its-own-price-is-known-before-reading
  (let [price (partial page/site-price {:costly-sites {"social.example" 21 "video.social.example" 30}})]
    (is (= [21 21 30 nil nil]
           (map price ["social.example" "www.social.example" "video.social.example" "notsocial.example" "a.example"])))
    (is (= [30 20 20] (map #(page/most-credits (merge {:max-pages 20} %)) [{:site-price 30} {:site-price 5} {}])))))

(deftest the-real-cost-of-a-page-is-the-one-the-provider-reports
  (is (= 1 (page/credits-used {:data {:metadata {:creditsUsed 1}}})))
  (is (nil? (page/credits-used {:data {:metadata {}}})))
  (is (nil? (page/credits-used {}))))

(deftest a-page-that-was-read-gives-its-title-and-text
  (is (= {:url "https://site.example/guide" :title "Guide" :text "# Guide\n\nBoil water."}
         (page/content "https://site.example/guide"
                       {:data {:markdown "# Guide\n\nBoil water.\n"
                               :metadata {:title " Guide " :statusCode 200}}})))
  (testing "a title given twice, or missing"
    (is (= ["Guide" ""]
           (map #(:title (page/content "https://site.example/" {:data {:markdown "Text" :metadata {:title %}}}))
                [["Guide" "Other"] nil])))))

(deftest a-page-that-came-from-elsewhere-names-the-place
  (let [came-from (fn [asked found]
                    (:redirected-to (page/content asked {:data {:markdown "Text" :metadata {:url found}}})))]
    (is (= "https://b.example/" (came-from "https://a.example/x" "https://b.example/")))
    (is (= [nil nil nil nil]
           (map came-from
                ["https://a.example/x" "https://a.example/x/" "https://a.example/x#part" "https://a.example/x"]
                ["https://a.example/x" "https://a.example/x" "https://a.example/x" nil])))))

(defn- refusal-of
  "The refusal of an answer that is not a readable page."
  [answer]
  (try
    (page/content "https://site.example/" answer)
    (catch clojure.lang.ExceptionInfo refusal
      (ex-data refusal))))

(deftest an-error-page-or-an-empty-one-is-refused-and-never-shown-as-content
  (is (= [{:reason :page-error :status 404} {:reason :page-error :status 500} {:reason :page-error :status 400}]
         (map #(refusal-of {:data {:markdown "Sorry!" :metadata {:statusCode %}}}) [404 500 400])))
  (is (= [{:reason :empty-page} {:reason :empty-page} {:reason :empty-page}]
         (map refusal-of [{:data {:markdown " \n" :metadata {:statusCode 200}}} {:data {}} {}])))
  (testing "a redirect that ended in text is a page"
    (is (= "Text" (:text (refusal-of {:data {:markdown "Text" :metadata {:statusCode 399}}}))))))

(deftest another-country-is-tried-only-when-it-may-help
  (is (= [true true true true true false false false false]
         (map (fn [[reason status]] (page/another-country-may-help? {:reason reason :status status}))
              [[:provider-refused 408] [:provider-refused 500] [:provider-refused 502] [:page-error 403]
               [:page-error 451]
               [:provider-refused 402] [:page-error 404] [:empty-page nil] [:monthly-limit nil]]))))
