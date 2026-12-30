(ns firecrawl-web.logic.markdown
  (:require [clojure.string :as str]))

(def source-marker
  "The line that names the page of a manual which the text below it came from."
  #"<!-- source: (\S+) -->")

(defn- fence-after
  "The code block a line leaves open: its opening signs and deepest end; nil outside one."
  [open line]
  (let [[_ indent signs more] (re-matches #"(\s*)(`{3,}(?=[^`]*$)|~{3,})(.*)" line)]
    (cond
      (nil? signs) open
      (nil? open) {:signs signs :deepest-end (+ 3 (count indent))}
      (and (str/blank? more)
           (str/starts-with? signs (:signs open))
           (<= (count indent) (:deepest-end open))) nil
      :else open)))

(defn- after-line
  "What is known at a line, given what was known at the one before."
  [{:keys [fence number source]} line]
  (let [page (second (re-matches source-marker line))]
    {:number (inc number)
     :line line
     :source (or page source)
     :starts-page? (some? page)
     :fence (when-not page (fence-after fence line))
     :level (when-not fence
              (some-> (re-find #"^#{1,6}(?=\s+\S)" line) count))}))

(defn carried
  "Every step of a reduction but its start."
  [step start things]
  (drop 1 (reductions step start things)))

(defn lines
  "The lines of a text with their number, heading level and source page."
  [text]
  (carried after-line {:number 0} (str/split-lines text)))
