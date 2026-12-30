(ns firecrawl-web.architecture-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]))

(def ^:private side-effect-symbols
  #{"slurp" "spit" "println" "http/request" "process/shell" "process/process" "fs/delete" "fs/move" "Instant/now"})

(defn- source-files
  "Every Clojure file of the skill."
  []
  (filter #(and (.isFile %) (str/ends-with? (.getName %) ".clj"))
          (file-seq (io/file "src"))))

(defn- function-forms
  "The function definitions in a source file."
  [source-file]
  (with-open [reader (java.io.PushbackReader. (io/reader source-file))]
    (->> (repeatedly #(read {:eof ::end :read-cond :allow} reader))
         (take-while #(not= ::end %))
         (filter #(and (seq? %) (#{'defn 'defn-} (first %))))
         doall)))

(defn- called-symbols
  "The names of everything a form calls."
  [form]
  (into #{}
        (comp (filter #(and (seq? %) (symbol? (first %)))) (map (comp str first)))
        (tree-seq coll? seq form)))

(defn- functions
  "Each function of the skill with what the rules ask about it."
  []
  (for [source-file (source-files)
        form (function-forms source-file)
        :let [called (called-symbols form)
              docstring (nth form 2 nil)]]
    {:function (str (.getName source-file) " " (second form))
     :docstring (when (string? docstring) docstring)
     :bang? (str/ends-with? (str (second form)) "!")
     :calls-effect? (boolean (some #(or (str/ends-with? % "!") (side-effect-symbols %)) called))
     :called called
     :plugin? (str/includes? (str source-file) "/plugin/")}))

(defn- breaking
  "The functions that break a rule, by name, leaving out those allowed to."
  ([broken?] (breaking broken? #{}))
  ([broken? allowed] (into [] (comp (filter broken?) (map :function) (remove allowed)) (functions))))

(deftest every-function-has-a-short-one-line-docstring
  (is (seq (functions)))
  (is (= [] (breaking (fn [{:keys [docstring]}]
                        (or (nil? docstring) (<= 90 (count docstring)) (str/includes? docstring "\n")))))))

(deftest side-effects-live-under-plugin-in-functions-named-with-a-bang
  (is (= [] (breaking (fn [{:keys [bang? calls-effect? plugin?]}]
                        (or (and bang? (not plugin?)) (and calls-effect? (not bang?))))))))

(deftest letter-case-never-depends-on-the-language-of-the-system
  (is (= [] (breaking (fn [{:keys [called]}]
                        (some #{"str/lower-case" "str/upper-case" ".toLowerCase" ".toUpperCase"} called))
                      #{"text.clj lower" "text.clj upper"}))))

(deftest logic-does-not-require-plugin
  (is (= [] (for [source-file (source-files)
                  :when (and (str/includes? (str source-file) "/logic/")
                             (str/includes? (slurp source-file) "firecrawl-web.plugin."))]
              (str source-file)))))
