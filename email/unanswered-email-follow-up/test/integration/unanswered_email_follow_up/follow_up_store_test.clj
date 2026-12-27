(ns unanswered-email-follow-up.follow-up-store-test
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is use-fixtures]]
            [unanswered-email-follow-up.logic.follow-up :as follow-up]
            [unanswered-email-follow-up.plugin.config :as config]
            [unanswered-email-follow-up.mail-fixture :as fixture]
            [unanswered-email-follow-up.plugin.follow-up-store :as store])
  (:import [java.nio.file DirectoryNotEmptyException Files LinkOption]
           [java.nio.file.attribute PosixFilePermissions]))

(use-fixtures :each fixture/delete-workspaces)

(defn- temporary-directory!
  "Create an isolated test workspace that the fixture deletes afterwards."
  []
  (fixture/workspace! "follow-up-store-test"))

(deftest json-round-trip-restores-direction-keywords-test
  (let [messages-directory (str (temporary-directory!) "/messages")]
    (store/write-messages! messages-directory [{:direction :incoming :message-id "one"}])
    (is (= :incoming (:direction (first (store/read-messages! messages-directory)))))))

(deftest json-round-trip-preserves-automation-headers-test
  (let [messages-directory (str (temporary-directory!) "/messages")
        message {:message-id "one" :provider :test :mailbox "All Mail"
                 :sent-at "2026-12-01T12:00:00Z" :direction :incoming
                 :subject "Report question" :body "Could you send the report?"
                 :from {:email "friend@example.com"} :to [{:email "owner@example.com"}]
                 :headers {"list-unsubscribe" "<https://example.com/leave>"
                           "auto-submitted" "no"}}
        locales (config/load-locales!
                 {:locale-files ["src/unanswered_email_follow_up/en_us.edn"]})]
    (store/write-messages! messages-directory [message])
    (let [messages (store/read-messages! messages-directory)]
      (is (= {"list-unsubscribe" "<https://example.com/leave>"
              "auto-submitted" "no"}
             (:headers (first messages))))
      (is (empty? (follow-up/candidates locales messages "2026-12-14T12:00:00Z"))))))

(defn- file-permissions
  "The names of a directory's files with their POSIX permission strings."
  [directory]
  (into {}
        (map (fn [file]
               [(.getName file)
                (PosixFilePermissions/toString
                 (Files/getPosixFilePermissions (.toPath file) (make-array LinkOption 0)))]))
        (.listFiles (io/file directory))))

(deftest state-lock-and-appended-message-files-are-owner-only-test
  (let [workspace (temporary-directory!)
        state-file (str workspace "/state/follow-ups.edn")
        messages-directory (str workspace "/messages")]
    (store/with-state-lock! state-file #(store/save-state! state-file {:version 1}))
    (store/append-messages! messages-directory [{:message-id "one"}])
    (is (= {"follow-ups.edn" "rw-------" "follow-ups.edn.lock" "rw-------"}
           (file-permissions (str workspace "/state"))))
    (is (= {"000000.json" "rw-------"} (file-permissions messages-directory)))))

(deftest appended-messages-take-the-first-free-numbers-test
  (let [messages-directory (str (temporary-directory!) "/messages")
        append! (fn [& ids]
                  (mapv #(.getName %) (store/append-messages! messages-directory (map #(hash-map :message-id %) ids))))]
    (is (= ["000000.json" "000001.json"] (append! "one" "two")))
    (is (= ["000002.json"] (append! "three")))
    (is (= ["one" "two" "three"] (mapv :message-id (store/read-messages! messages-directory))))))

(deftest only-json-message-files-are-read-and-replaced-test
  (let [messages-directory (str (temporary-directory!) "/messages")
        message-ids #(mapv :message-id (store/read-messages! messages-directory))]
    (store/write-messages! messages-directory [{:message-id "old"}])
    (spit (str messages-directory "/notes.txt") "not a message")
    (.mkdir (io/file messages-directory "folder.json"))
    (is (= ["old"] (message-ids)))
    (store/write-messages! messages-directory [{:message-id "new"}])
    (is (= ["new"] (message-ids)))
    (is (= #{"000000.json" "folder.json" "notes.txt"} (set (.list (io/file messages-directory)))))))

(deftest headers-that-are-not-a-map-are-read-unchanged-test
  (let [messages-directory (str (temporary-directory!) "/messages")
        messages [{:headers ["list-id" "precedence"]} {:headers "none"} {:headers nil}]]
    (store/write-messages! messages-directory messages)
    (is (= messages (store/read-messages! messages-directory)))))

(deftest reclaiming-a-collection-keeps-files-it-did-not-write-test
  (let [messages-directory (str (temporary-directory!) "/messages")
        collection-id "123e4567-e89b-42d3-a456-426614174000"
        collection (str messages-directory "/" collection-id)
        unknown-files #{"notes.txt" "draft.tmp" ".message-notes.txt"}]
    (store/write-messages! collection [{:message-id "one"}])
    (doseq [unknown-file unknown-files]
      (spit (str collection "/" unknown-file) "unknown"))
    (is (thrown? DirectoryNotEmptyException
                 (store/reclaim-collections! messages-directory collection-id true)))
    (is (= unknown-files (set (.list (io/file collection)))))))
