(ns firecrawl-web.logic.library-test
  (:require [clojure.test :refer [deftest is testing]]
            [firecrawl-web.logic.library :as library]))

(def ^:private settings
  {:excluded-sites ["shop.example.br"]
   :alexandria {:mode :free :max-suggestions 2 :max-credits-per-call 5 :deny ["closed" "open/secrets" "*/people"]}})

(defn- barred
  "Why a tool with some price may not run in some mode."
  [mode price & {:as more}]
  (library/barrier (assoc-in settings [:alexandria :mode] mode) (merge {:id "open/papers/search" :price price} more)))

(deftest a-mode-decides-which-prices-may-run
  (is (= [:library-off :library-off] [(barred :off 0) (barred :off 5)]))
  (is (= [nil :tool-not-free] [(barred :free 0) (barred :free 1)]))
  (is (= [nil nil :tool-too-expensive] [(barred :paid 0) (barred :paid 5) (barred :paid 6)]))
  (testing "a price that is missing, or due for each record, is never known before"
    (is (= (repeat 4 :tool-price-unknown)
           [(barred :free nil) (barred :paid nil) (barred :free 0 :per-record true)
            (barred :paid 1 :per-record true)]))))

(deftest denied-tools-never-run
  (is (= [:tool-denied :tool-denied :tool-denied :tool-denied :tool-denied :tool-denied nil nil nil nil]
         (map #(library/barrier settings {:id % :price 0})
              ["closed/papers/search" "closed/x" "open/secrets" "open/secrets/read" "any/people/search"
               "shop-example-br/products"
               "closed-door/papers" "open/secrets-list" "any/peoples/search" "any/find/people"]))))

(deftest a-shop-is-denied-however-its-name-is-written
  (is (= :tool-denied
         (library/closed (assoc settings :excluded-sites ["SHOP.Example.BR"]) "shop-example-br/products"))))

(deftest tools-are-named-by-provider-and-capability
  (is (= {:provider "a-b" :capability "papers/get_paper"} (library/named "a-b/papers/get_paper")))
  (is (= [nil nil nil nil nil] (map library/named ["a" "a/" "/b" "a/b c" "a/../b"]))))

(deftest what-is-asked-of-the-library
  (is (= {:method :post :path "/search" :body {:query "asthma" :sources ["alexandria"] :limit 5 :toolDetail "summary"}}
         (library/find-request "asthma" 5)))
  (is (= {:method :post :path "/scrape"
          :body {:alexandria {:provider "firecrawl" :capability "find-tools"
                              :options {:providers ["a"] :capabilities ["b/c"] :level "tools" :expand ["options"]}}}}
         (library/contract-request {:provider "a" :capability "b/c"})))
  (is (= {:method :post :path "/scrape" :body {:alexandria {:provider "a" :capability "b/c" :options {"k" 1}}}}
         (library/run-request {:provider "a" :capability "b/c"} {"k" 1}))))

(deftest tools-offered-by-a-search
  (let [answer {:data {:tools [{:id "a/b" :name "B" :description "Finds  b.\n" :creditsCost 0 :perRecord false :next {}}
                               {:id "c/d" :creditsCost "5" :perRecord true} {:id "not a tool" :creditsCost 0}]}}]
    (is (= [{:id "a/b" :price 0 :per-record false :description "Finds b."}
            {:id "c/d" :price nil :per-record true :description ""}]
           (library/offered answer)))
    (is (= [] (library/offered {:data {}})))
    (testing "only those that may run are suggested, and not too many"
      (is (= ["a/b"] (map :id (library/suggestions settings (library/offered answer)))))
      (is (= ["a/1" "a/2"]
             (map :id (library/suggestions settings (map #(hash-map :id (str "a/" %) :price 0) [1 2 3]))))))))

(defn- refusal-of
  "What an answer that holds no result is refused with."
  [read-answer answer]
  (try
    (read-answer answer)
    (catch clojure.lang.ExceptionInfo refusal
      (ex-data refusal))))

(defn- library-answer
  "An answer of the library around one entry."
  [entry]
  {:data {:alexandria [entry] :creditsCost 3}})

(deftest a-contract-tells-the-price-and-the-inputs
  (let [options [{:name "query" :type "string" :required true :about "Words."}]
        listed
        (fn [& ids]
          (library-answer {:data {:items (mapv #(hash-map :id % :creditsCost 0 :perRecord false :description "D"
                                                          :options options)
                                               ids)}}))]
    (is (= {:id "a/b" :price 0 :per-record false :description "D" :options options}
           (library/contract "a/b" (listed "a/bc" "a/b"))))
    (is (= [{:reason :unknown-tool} {:reason :unknown-tool} {:reason :unknown-tool}]
           (map (partial refusal-of (partial library/contract "a/b"))
                [(listed "a/bc") (library-answer {:error {:code "invalid_option"}}) {}])))))

(deftest a-result-is-the-data-without-its-empty-parts
  (is (= {"a" [1 {"b" 0}] "ok" false}
         (library/lean {"a" [1 nil {"b" 0 "c" nil "d" "" "e" []}] "ok" false "f" {"g" nil}})))
  (is (= {:x 1} (library/result (library-answer {:data {:x 1}}))))
  (is (= [{:reason :tool-error :code "invalid_option" :message "No k."} {:reason :unexpected-answer}
          {:reason :unexpected-answer}]
         (map (partial refusal-of library/result)
              [(library-answer {:error {:code "invalid_option" :message "No k." :status 400}}) (library-answer {})
               {}])))
  (is (= [3 nil nil] (map library/credits-used [(library-answer {}) {} {:data {:creditsCost "3"}}]))))

(deftest web-addresses-are-found-at-any-depth-of-the-inputs
  (is (= ["https://a.example/" "HTTP://b.example/x"]
         (library/addresses-in {:url " https://a.example/ " :limit 5 :note "see https://c.example/"
                                :pages [{:at ["HTTP://b.example/x" nil true]}]})))
  (is (= [] (library/addresses-in {}))))

(deftest every-text-of-the-inputs-is-found-at-any-depth
  (is (= #{"tea" "see https://c.example/" "deep"}
         (set (library/texts-in {:query "tea" :limit 5
                                 :pages [{:note "see https://c.example/" :at ["deep" nil true]}]}))))
  (is (= [] (library/texts-in {}))))
