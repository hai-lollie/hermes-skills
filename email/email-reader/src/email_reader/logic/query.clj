(ns email-reader.logic.query
  (:require [clojure.string :as str]))

(defn- search-term
  "One query term, quoted as a phrase when it holds more than one word."
  [term]
  (if (str/includes? term " ") (str "\"" term "\"") term))

(defn lookback-and-any-term
  "Query terms for mail from the last days that matches any of the terms."
  [lookback-days terms]
  (cond-> [(str "date:" lookback-days "d")]
    (seq terms) (conj (str "(" (str/join " or " (map search-term terms)) ")"))))
