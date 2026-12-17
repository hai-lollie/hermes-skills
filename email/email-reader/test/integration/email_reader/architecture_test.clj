(ns email-reader.architecture-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]))

(def ^:private effectful-requires
  #{'babashka.process 'clojure.java.io 'clojure.data.json})

(defn- source-files
  "Every Clojure source file of the skill."
  []
  (filter #(and (.isFile %) (str/ends-with? (.getName %) ".clj"))
          (file-seq (io/file "src"))))

(defn- forms-in
  "Every top-level form of one source file."
  [source-file]
  (with-open [reader (java.io.PushbackReader. (io/reader source-file))]
    (loop [forms []]
      (let [form (read {:eof ::eof :read-cond :allow} reader)]
        (if (= ::eof form)
          forms
          (recur (conj forms form)))))))

(defn- required-namespaces
  "The namespaces a file's ns form requires."
  [source-file]
  (let [ns-form (first (forms-in source-file))]
    (set (for [clause (rest ns-form)
               :when (and (seq? clause) (= :require (first clause)))
               spec (rest clause)]
           (if (sequential? spec) (first spec) spec)))))

(deftest every-function-has-a-short-one-line-docstring-test
  (doseq [source-file (source-files)
          form (forms-in source-file)
          :when (and (seq? form) (#{'defn 'defn-} (first form)))
          :let [docstring (when (string? (nth form 2 nil)) (nth form 2))]]
    (is (string? docstring) (str "Missing docstring: " source-file " " (second form)))
    (is (and docstring (< (count docstring) 90) (not (str/includes? docstring "\n")))
        (str "Docstring must be one line under 90 chars: " source-file " " (second form)))))

(deftest logic-stays-free-of-effects-test
  (doseq [source-file (source-files)
          :when (str/includes? (str source-file) "/logic/")
          required (required-namespaces source-file)]
    (is (not (or (effectful-requires required) (str/includes? (str required) ".plugin.")))
        (str source-file " requires " required))))
