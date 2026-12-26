(ns shopping-protocol.logic.letter-case
  (:import [java.util Locale]))

(defn lower
  "Any value's text in lower case by the same rules on every machine, whatever its language."
  [text]
  (.toLowerCase (.toString ^Object text) Locale/ROOT))

(defn upper
  "Any value's text in capitals by the same rules on every machine, whatever its language."
  [text]
  (.toUpperCase (.toString ^Object text) Locale/ROOT))
