(ns proton-drive.architecture-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]))

(def ^:private side-effect-symbols
  #{"slurp" "spit" "println" "deliver" "reset!" "swap!"
    "clojure.java.io/delete-file" "io/delete-file"
    "java.nio.file.Files/move" "Files/move" "java.nio.file.Files/copy" "Files/copy"
    "java.nio.file.Files/write" "Files/write" "java.nio.file.Files/readAllBytes" "Files/readAllBytes"
    "Files/createTempDirectory" "Files/createDirectories" "Files/setPosixFilePermissions"
    "babashka.process/shell" "process/shell" "babashka.process/process" "process/process"
    "process/destroy-tree" "System/getenv"})

(defn- source-files
  "Find every Clojure source file in the project."
  []
  (filter #(and (.isFile %) (str/ends-with? (.getName %) ".clj"))
          (file-seq (io/file "src"))))

(defn- forms-in
  "Read all top-level forms from one source file."
  [source-file]
  (with-open [reader (java.io.PushbackReader. (io/reader source-file))]
    (loop [forms []]
      (let [form (read {:eof ::eof :read-cond :allow} reader)]
        (if (= ::eof form)
          forms
          (recur (conj forms form)))))))

(defn- function-forms
  "Select function definitions from one source file."
  [source-file]
  (filter #(and (seq? %) (#{'defn 'defn-} (first %))) (forms-in source-file)))

(defn- function-docstring
  "Return a function form's docstring when present."
  [form]
  (when (string? (nth form 2 nil))
    (nth form 2)))

(defn- called-symbols
  "Find symbols used in function-call operator positions."
  [form]
  (set (for [expression (tree-seq coll? seq form)
             :when (and (seq? expression) (symbol? (first expression)))]
         (first expression))))

(deftest every-function-has-a-short-one-line-docstring-test
  (doseq [source-file (source-files)
          form (function-forms source-file)
          :let [docstring (function-docstring form)]]
    (is (string? docstring) (str "Missing docstring: " source-file " " (second form)))
    (is (and docstring (< (count docstring) 90))
        (str "Docstring must be under 90 chars: " source-file " " (second form)))
    (is (and docstring (not (str/includes? docstring "\n")))
        (str "Docstring must be one line: " source-file " " (second form)))))

(deftest impure-functions-and-their-callers-live-under-plugin-test
  (doseq [source-file (source-files)
          form (function-forms source-file)
          :let [function-name (str (second form))
                bang-name? (str/ends-with? function-name "!")
                symbols (called-symbols form)
                calls-bang? (some #(str/ends-with? (str %) "!") symbols)
                calls-side-effect? (some side-effect-symbols (map str symbols))
                plugin? (str/includes? (str source-file) "/plugin/")]]
    (is (or (not bang-name?) plugin?)
        (str "Bang function outside plugin: " source-file " " function-name))
    (is (or (not calls-bang?) bang-name?)
        (str "Bang caller lacks bang: " source-file " " function-name))
    (is (or (not calls-bang?) plugin?)
        (str "Bang caller outside plugin: " source-file " " function-name))
    (is (or plugin? (not calls-side-effect?))
        (str "Side effect outside plugin: " source-file " " function-name))
    (is (or (not calls-side-effect?) bang-name?)
        (str "Side-effecting function lacks bang: " source-file " " function-name))))
