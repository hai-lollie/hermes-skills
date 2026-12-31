(ns package-tracker.logic.page
  (:require [clojure.string :as str]
            [tick.core :as t])
  (:import [java.net URI]))

(defn iso-date?
  "Whether a value is the text of a real calendar date, as yyyy-MM-dd."
  [value]
  (boolean (and (string? value)
                (try (t/date value)
                     (catch Exception _ nil)))))

(defn iso-instant?
  "Whether a value is the text of a moment in UTC, such as 2027-01-31T12:00:00Z."
  [value]
  (boolean (and (string? value)
                (try (t/instant value)
                     (catch Exception _ nil)))))

(defn short-text?
  "Whether a value is one line of text, not blank and at most limit characters long."
  [value limit]
  (and (string? value)
       (not (str/blank? value))
       (<= (count value) limit)
       (nil? (re-find #"\p{Cntrl}" value))))

(defn delivery-code?
  "Whether a value is a code for the courier: 3 to 20 letters or digits as text."
  [value]
  (boolean (and (string? value) (re-matches #"[\p{L}\p{N}]{3,20}" value))))

(defn link?
  "Whether a value is a full web address with one of the allowed schemes."
  [value schemes]
  (boolean (and (string? value)
                (try (let [address (URI. value)]
                       (and (contains? schemes (.getScheme address))
                            (.getHost address)))
                     (catch Exception _ nil)))))

(defn refusal
  "The exception for a refused change: its reason and each field to fix, never a value."
  [reason problems]
  (ex-info (str "Nothing was changed. " (str/join "; " (map #(str/join " " %) problems)) ".")
           {:reason reason :problems (vec problems)}))

(defn usable
  "Return a page reading, or refuse it naming each field a problem was found in."
  [reading problems]
  (if-let [found (seq (remove nil? problems))]
    (throw (refusal :unusable-reading found))
    reading))
