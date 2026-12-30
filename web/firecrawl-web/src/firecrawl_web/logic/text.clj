(ns firecrawl-web.logic.text
  (:require [clojure.data.json :as json]
            [clojure.string :as str])
  (:import [java.util Locale]))

(defn lower
  "Text in lower case, the same on every system whatever its language."
  [text]
  (.toLowerCase (str text) Locale/ROOT))

(defn upper
  "Text in capitals, the same on every system whatever its language."
  [text]
  (.toUpperCase (str text) Locale/ROOT))

(defn shortened
  "Text of at most limit characters, cut after a whole word and marked when it was longer."
  [text limit]
  (if (<= (count text) limit)
    text
    (let [room (- limit 2)
          word-end (apply max 0 (keep #(str/last-index-of text % room) [" " "\n"]))]
      (str (subs text 0 (if (pos? word-end) word-end room)) " …"))))

(def ^:private unescaped
  "Options that keep letters and slashes of JSON text readable."
  {:escape-slash false :escape-unicode false})

(defn as-json
  "Data as one line of JSON."
  [data]
  (json/write-str data unescaped))

(defn as-indented-json
  "Data as JSON that is easy to read by line."
  [data]
  (json/write-str data (assoc unescaped :indent true)))
