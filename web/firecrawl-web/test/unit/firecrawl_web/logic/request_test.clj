(ns firecrawl-web.logic.request-test
  (:require [clojure.test :refer [deftest is testing]]
            [firecrawl-web.logic.request :as request]))

(defn- refusal-of
  "What the refusal of a command line says."
  [& command-line]
  (try
    (request/command-request command-line)
    (catch clojure.lang.ExceptionInfo refusal
      (ex-data refusal))))

(deftest a-command-line-names-a-command-and-its-options
  (testing "a search, its words joined into one question"
    (is (= {:command :search :subject "how to brew tea" :options {:via "terminal"}}
           (request/command-request ["search" "how" "to" "brew tea"])))
    (is (= {:command :search :subject "tea"
            :options {:via "web_search" :edn true :limit 10 :country "BR" :since "2026-01-01" :until "2026-01-31"
                      :site ["a.example" "b.example"] :category ["research"]}}
           (request/command-request ["search" "tea" "--limit" "10" "--country" "br" "--since" "2026-01-01"
                                     "--until" "2026-01-31" "--site" "a.example" "--site" "b.example"
                                     "--category" "research" "--edn" "--via" "web_search"]))))
  (testing "a page to read"
    (is (= {:command :read :subject "https://a.example/" :options
            {:via "terminal" :links true :fresh true :max-pages 3}}
           (request/command-request ["read" "https://a.example/" "--links" "--fresh" "--max-pages" "3"])))
    (is (true? (get-in (request/command-request ["read" "https://a.example/" "--costly"]) [:options :costly]))))
  (testing "reports"
    (is (= {:command :usage :subject nil :options {:via "terminal" :month "2026-02" :by :site}}
           (request/command-request ["usage" "--month" "2026-02" "--by" "site"])))
    (is (= {:command :credits :subject nil :options {:via "terminal"}} (request/command-request ["credits"]))))
  (testing "a question about a page, and a manual to keep"
    (is (= {:command :ask :subject "https://a.example/"
            :options {:via "web_ask" :about "how to brew" :max-chars 500 :remote true :fresh true}}
           (request/command-request ["ask" "https://a.example/" "--about" "how to brew" "--max-chars" "500" "--remote"
                                     "--fresh" "--via" "web_ask"])))
    (is (= {:command :manual :subject "https://a.example/" :options {:via "terminal" :max-pages 80}}
           (request/command-request ["manual" "https://a.example/" "--max-pages" "80"]))))
  (testing "the library of data tools"
    (is (= {:command :library :subject {:action "find" :about "asthma trials"} :options {:via "terminal" :limit 3}}
           (request/command-request ["library" "find" "asthma" "trials" "--limit" "3"])))
    (is (= {:command :library :subject {:action "run" :about "a/b"}
            :options {:via "terminal" :options {"query" "tea" "k" 2} :fresh true}}
           (request/command-request ["library" "run" "a/b" "--options" "{\"query\": \"tea\", \"k\": 2}" "--fresh"])))
    (is (= {:action "show" :about "a/b"} (:subject (request/command-request ["library" "show" "a/b"]))))
    (is (= "papers" (get-in (request/command-request ["search" "tea" "--source" "papers"]) [:options :source]))))
  (testing "the saved copies"
    (is (= {:command :cache :subject "clear" :options {:via "terminal" :site ["a.example"]}}
           (request/command-request ["cache" "clear" "--site" "a.example"])))
    (is (= "list" (:subject (request/command-request ["cache" "list"])))))
  (testing "help, asked for or not"
    (is (= [{:command :help} {:command :help} {:command :help}]
           (map request/command-request [["help"] ["--help"] []])))))

(deftest the-format-asked-for-is-an-option-and-never-a-word-of-the-search
  (is (= [:json :edn :json nil nil nil]
         (map request/format-asked [["search" "tea" "--json"] ["search" "tea" "--edn"] ["credits" "--edn" "--json"]
                                    ["search" "--" "--json"] ["search" "--" "--edn"] []])))
  (testing "in every way that switches it on"
    (is (= [:json :edn nil nil]
           (map request/format-asked [["credits" "--json=true"] ["credits" "--edn=TRUE"] ["credits" "--json=false"]
                                      ["search" "tea--json"]])))))

(deftest a-search-may-start-with-a-clojure-keyword
  (is (= {:command :search :subject ":parallel option" :options {:via "terminal" :limit 3}}
         (request/command-request ["search" ":parallel option" "--limit" "3"])
         (request/command-request ["search" ":parallel" "option" "--limit" "3"])
         (request/command-request ["search" "--limit" "3" ":parallel" "option"])))
  (testing "and with dashes, after a lone --"
    (is (= "--parallel option"
           (:subject (request/command-request ["search" "--limit" "3" "--" "--parallel option"]))))))

(deftest the-smallest-and-largest-numbers-are-accepted
  (is (= [1 100] (map #(get-in (request/command-request ["search" "tea" "--limit" %]) [:options :limit]) ["1" "100"])))
  (is (= [1 1000] (map #(get-in (request/command-request ["read" "https://a.example/" "--max-pages" %])
                                [:options :max-pages])
                       ["1" "1000"])))
  (is (= [100 20000] (map #(get-in (request/command-request ["ask" "https://a.example/" "--about" "x" "--max-chars" %])
                                   [:options :max-chars])
                          ["100" "20000"]))))

(deftest a-command-line-that-asks-for-something-else-is-refused
  (is (= {:reason :unknown-command} (refusal-of "buy" "tea")))
  (is (= {:reason :missing-subject} (refusal-of "search")))
  (is (= {:reason :missing-subject} (refusal-of "search" "  ")))
  (is (= {:reason :missing-subject} (refusal-of "read")))
  (is (= {:reason :unexpected-argument} (refusal-of "read" "https://a.example/" "https://b.example/")))
  (is (= {:reason :unexpected-argument} (refusal-of "credits" "now")))
  (is (= {:reason :missing-subject} (refusal-of "cache")))
  (is (= [{:reason :missing-subject} {:reason :missing-subject} {:reason :unexpected-argument}
          {:reason :unexpected-argument}]
         [(refusal-of "library") (refusal-of "library" "find") (refusal-of "library" "burn" "a/b")
          (refusal-of "library" "show" "a/b" "c/d")]))
  (is (= [{:reason :missing-question} {:reason :missing-question}]
         [(refusal-of "ask" "https://a.example/") (refusal-of "ask" "https://a.example/" "--about" " ")]))
  (is (= [{:reason :unexpected-argument} {:reason :unexpected-argument}]
         [(refusal-of "cache" "burn") (refusal-of "cache" "list" "clear")]))
  (doseq [[option & command-line] [[:limit "search" "tea" "--limit" "0"] [:limit "search" "tea" "--limit" "101"]
                                   [:limit "search" "tea" "--limit" "many"] [:country "search" "tea" "--country" "BRA"]
                                   [:since "search" "tea" "--since" "yesterday"]
                                   [:until "search" "tea" "--until" "2026-02-30"]
                                   [:site "search" "tea" "--site" "https://a.example/"]
                                   [:site "search" "tea" "--site" (apply str (concat (repeat 50000 "a.") ["example"]))]
                                   [:category "search" "tea" "--category" "cats"]
                                   [:category "search" "tea" "--category" "gov" "--category" "cats"]
                                   [:site "search" "tea" "--site" "a.example" "--site" "b.example/x"]
                                   [:max-pages "read" "https://a.example/" "--max-pages" "0"]
                                   [:max-pages "read" "https://a.example/" "--max-pages" "1001"]
                                   [:max-chars "ask" "https://a.example/" "--about" "x" "--max-chars" "99"]
                                   [:max-chars "ask" "https://a.example/" "--about" "x" "--max-chars" "20001"]
                                   [:options "library" "run" "a/b" "--options" "[1]"]
                                   [:options "library" "run" "a/b" "--options" "{oops"]
                                   [:source "search" "tea" "--source" "books"]
                                   [:source "search" "tea" "--source" "papers" "--site" "a.example"]
                                   [:source "search" "tea" "--source" "papers" "--category" "gov"]
                                   [:links "search" "tea" "--links"] [:via "search" "tea" "--via" "elsewhere"]
                                   [:month "usage" "--month" "March"] [:by "usage" "--by" "colour"]]]
    (is (= {:reason :invalid-option :option option} (apply refusal-of command-line)) (pr-str command-line))))
