(ns package-tracker.tracking-store-test
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is use-fixtures]]
            [package-tracker.plugin.tracking-store :as store]
            [package-tracker.workspace :as workspace]))

(use-fixtures :once workspace/delete-workspaces-fixture)

(defn- runtime-directory!
  "A messages directory holding one JSON message beside a note and a folder named like JSON."
  []
  (let [directory (workspace/workspace! "package-tracker-store")]
    (spit (str directory "/message.json") "{\"message-id\":\"synthetic-store-1\"}")
    (spit (str directory "/notes.txt") "not a message")
    (.mkdirs (io/file directory "archive.json"))
    directory))

(deftest only-json-files-are-read-as-messages-test
  (is (= [{:message-id "synthetic-store-1"}]
         (store/read-messages! (runtime-directory!)))))

(deftest deleting-messages-leaves-other-files-and-folders-test
  (let [directory (runtime-directory!)]
    (store/delete-messages! directory)
    (is (= #{"notes.txt" "archive.json"}
           (set (.list (io/file directory)))))))
