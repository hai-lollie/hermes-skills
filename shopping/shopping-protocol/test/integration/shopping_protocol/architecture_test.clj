(ns shopping-protocol.architecture-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]))

(def ^:private side-effect-symbols
  #{"slurp" "spit" "println" "prn" "clojure.java.io/delete-file" "java.nio.file.Files/move"
    "java.nio.file.Files/writeString" "System/getenv"})

(defn- source-files
  "Every Clojure source file of the skill."
  []
  (filter #(and (.isFile %) (str/ends-with? (.getName %) ".clj"))
          (file-seq (io/file "src"))))

(defn- forms-in
  "Read every top-level form of a source file."
  [source-file]
  (with-open [reader (java.io.PushbackReader. (io/reader source-file))]
    (loop [forms []]
      (let [form (read {:eof ::eof :read-cond :allow} reader)]
        (if (= ::eof form)
          forms
          (recur (conj forms form)))))))

(defn- function-forms
  "The defn and defn- forms of a source file."
  [source-file]
  (filter #(and (seq? %) (#{'defn 'defn-} (first %))) (forms-in source-file)))

(defn- called-symbols
  "Every symbol in call position inside a form."
  [form]
  (set (for [expression (tree-seq coll? seq form)
             :when (and (seq? expression) (symbol? (first expression)))]
         (first expression))))

(defn- required-namespaces
  "The namespaces a source file requires."
  [source-file]
  (let [ns-form (first (forms-in source-file))]
    (for [clause (rest ns-form)
          :when (and (seq? clause) (= :require (first clause)))
          spec (rest clause)]
      (str (if (sequential? spec) (first spec) spec)))))

(deftest every-function-has-a-short-one-line-docstring
  (doseq [source-file (source-files)
          form (function-forms source-file)
          :let [docstring (when (string? (nth form 2 nil)) (nth form 2))]]
    (is (and (string? docstring) (< (count docstring) 90) (not (str/includes? docstring "\n")))
        (str "Docstring missing, too long or multi-line: " source-file " " (second form)))))

(deftest impure-functions-and-their-callers-live-under-plugin
  (doseq [source-file (source-files)
          form (function-forms source-file)
          :let [function-name (str (second form))
                symbols (called-symbols form)
                plugin? (str/includes? (str source-file) "/plugin/")
                impure? (or (some #(str/ends-with? (str %) "!") symbols)
                            (some side-effect-symbols (map str symbols)))]]
    (is (or plugin? (not (str/ends-with? function-name "!")))
        (str "Bang function outside plugin: " source-file " " function-name))
    (is (or plugin? (not impure?))
        (str "Side effect outside plugin: " source-file " " function-name))))

(deftest logic-never-depends-on-plugins
  (doseq [source-file (source-files)
          :when (str/includes? (str source-file) "/logic/")
          required (required-namespaces source-file)]
    (is (not (str/includes? required ".plugin.")) (str source-file " requires " required))))

(def ^:private case-helper-file "src/shopping_protocol/logic/letter_case.clj")

(deftest letter-case-is-changed-only-through-the-locale-independent-helper
  (is (= [] (for [source-file (source-files)
                  :when (not= (.getPath (io/file case-helper-file)) (.getPath source-file))
                  [number line] (map-indexed vector (str/split-lines (slurp source-file)))
                  :when (re-find #"str/(lower|upper)-case|\.to(Lower|Upper)Case" line)]
              (str source-file ":" (inc number)))))
  (is (re-find #"Locale/ROOT" (slurp case-helper-file))))
