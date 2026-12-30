(ns firecrawl-web.logic.markdown
  (:require [clojure.string :as str]))

(def source-marker
  "The line that names the page of a manual which the text below it came from."
  #"<!-- source: (\S+) -->")

(defn- after-line
  "What is known at a line, given what was known at the one before."
  [{:keys [in-code? number source]} line]
  (let [page (second (re-matches source-marker line))
        fence? (boolean (re-find #"^\s*(?:```|~~~)" line))]
    {:number (inc number)
     :line line
     :source (or page source)
     :starts-page? (some? page)
     :in-code? (and (nil? page) (not= fence? in-code?))
     :level (when-not (or fence? in-code?)
              (some-> (re-find #"^#{1,6}(?=\s+\S)" line) count))}))

(defn carried
  "Every step of a reduction but its start."
  [step start things]
  (drop 1 (reductions step start things)))

(defn lines
  "The lines of a text with their number, heading level and source page."
  [text]
  (carried after-line {:in-code? false :number 0} (str/split-lines text)))
