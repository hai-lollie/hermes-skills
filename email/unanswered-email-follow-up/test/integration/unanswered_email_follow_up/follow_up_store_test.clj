(ns unanswered-email-follow-up.follow-up-store-test
  (:require [clojure.test :refer [deftest is]]
            [unanswered-email-follow-up.plugin.follow-up-store :as store])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- temporary-directory!
  "Create an isolated store test workspace."
  []
  (str (Files/createTempDirectory "follow-up-store-test" (make-array FileAttribute 0))))

(deftest json-round-trip-restores-direction-keywords-test
  (let [messages-directory (str (temporary-directory!) "/messages")]
    (store/write-messages! messages-directory [{:direction :incoming :message-id "one"}])
    (is (= :incoming (:direction (first (store/read-messages! messages-directory)))))))
