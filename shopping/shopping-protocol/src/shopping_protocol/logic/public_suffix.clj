(ns shopping-protocol.logic.public-suffix
  (:require [clojure.string :as str])
  (:import [java.net IDN]))

(defn- ascii-name
  "A domain name in lower-case ASCII, with Unicode labels in their xn-- form."
  [domain]
  (str/lower-case (IDN/toASCII domain IDN/ALLOW_UNASSIGNED)))

(defn- add-rule
  "Add one line of the list to the rule set: a suffix, a wildcard or an exception."
  [rules line]
  (let [rule (first (str/split (str/trim line) #"\s+"))]
    (cond
      (or (str/blank? rule) (str/starts-with? rule "//")) rules
      (str/starts-with? rule "!") (update rules :exceptions conj (ascii-name (subs rule 1)))
      (str/starts-with? rule "*.") (update rules :wildcards conj (ascii-name (subs rule 2)))
      :else (update rules :suffixes conj (ascii-name rule)))))

(defn rule-set
  "The suffix, wildcard and exception rules of a Public Suffix List text, both sections."
  [text]
  (reduce add-rule {:suffixes #{} :wildcards #{} :exceptions #{}} (str/split-lines text)))

(defn public-suffix?
  "True when an ASCII domain is itself a public suffix, so it names no single site."
  [{:keys [suffixes wildcards exceptions]} domain]
  (let [domain (str/lower-case domain)
        [_ parent] (str/split domain #"\." 2)]
    (boolean (and (not (exceptions domain))
                  (or (nil? parent) (suffixes domain) (wildcards parent))))))

(defn suffixes-below?
  "True when some rule makes a public suffix of a name below an ASCII domain."
  [{:keys [suffixes wildcards]} domain]
  (let [domain (str/lower-case domain)
        below? #(str/ends-with? % (str "." domain))]
    (boolean (or (some below? suffixes) (some #(or (= domain %) (below? %)) wildcards)))))
