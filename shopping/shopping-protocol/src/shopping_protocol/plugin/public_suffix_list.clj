(ns shopping-protocol.plugin.public-suffix-list
  (:require [clojure.java.io :as io]
            [shopping-protocol.logic.public-suffix :as public-suffix]))

(def ^:private bundled-list (delay (public-suffix/rule-set (slurp (io/resource "public_suffix_list.dat")))))

(defn rule-set!
  "The rules of the bundled Public Suffix List, read from the classpath once."
  []
  @bundled-list)
