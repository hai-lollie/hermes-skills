(ns unanswered-email-follow-up.durability-test
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [unanswered-email-follow-up.mail-fixture :as fixture]
            [unanswered-email-follow-up.plugin.follow-up-store :as store])
  (:import [java.nio.file AtomicMoveNotSupportedException Files]))

(use-fixtures :each fixture/delete-workspaces)

(defn- temporary-directory!
  "Create an isolated test workspace that the fixture deletes afterwards."
  []
  (fixture/workspace! "follow-up-durability-test"))

(deftest concurrent-state-updates-are-serialized-test
  (let [state-file (str (temporary-directory!) "/follow-ups.edn")
        update-state! (fn []
                        (store/with-state-lock!
                          state-file
                          (fn []
                            (let [state (store/read-state! state-file)]
                              (Thread/sleep 2)
                              (store/save-state! state-file (update state :version inc))))))]
    (store/save-state! state-file {:version 0})
    (let [workers (mapv (fn [_]
                          (future (dotimes [_ 5] (update-state!))))
                        (range 4))]
      (run! deref workers))
    (is (= 20 (:version (store/read-state! state-file))))))

(deftest unsupported-atomic-replacement-fails-without-corruption-test
  (let [workspace (temporary-directory!)
        state-file (str workspace "/follow-ups.edn")]
    (store/save-state! state-file {:version 1})
    (with-redefs [store/atomic-move! (fn [_ _]
                                       (throw (AtomicMoveNotSupportedException.
                                               "source" "target" "unsupported")))]
      (is (thrown? clojure.lang.ExceptionInfo
                   (store/save-state! state-file {:version 2}))))
    (is (= {:version 1} (store/read-state! state-file)))
    (is (= ["follow-ups.edn"] (vec (sort (.list (java.io.File. workspace))))))))

(deftest transient-mail-files-are-deterministic-and-owner-only-test
  (let [messages-directory (str (temporary-directory!) "/messages")
        message {:message-id "synthetic-message" :body "synthetic body"}]
    (store/write-messages! messages-directory [message])
    (store/write-messages! messages-directory [message])
    (let [message-file (java.io.File. messages-directory "000000.json")
          directory-permissions (set (map str (Files/getPosixFilePermissions
                                               (.toPath (java.io.File. messages-directory))
                                               (make-array java.nio.file.LinkOption 0))))
          file-permissions (set (map str (Files/getPosixFilePermissions
                                          (.toPath message-file)
                                          (make-array java.nio.file.LinkOption 0))))]
      (is (= ["000000.json"] (vec (.list (java.io.File. messages-directory)))))
      (is (= #{"OWNER_READ" "OWNER_WRITE" "OWNER_EXECUTE"} directory-permissions))
      (is (= #{"OWNER_READ" "OWNER_WRITE"} file-permissions)))))

(deftest append-failure-preserves-existing-message-and-retry-keeps-both-test
  (let [messages-directory (str (temporary-directory!) "/messages")
        gmail {:message-id "gmail" :direction :incoming}
        proton {:message-id "proton" :direction :incoming}]
    (store/write-messages! messages-directory [gmail])
    (with-redefs [store/atomic-move! (fn [_ _]
                                       (throw (java.io.IOException. "append failed")))]
      (is (thrown? java.io.IOException
                   (store/append-messages! messages-directory [proton]))))
    (is (= ["gmail"] (mapv :message-id (store/read-messages! messages-directory))))
    (store/append-messages! messages-directory [proton])
    (is (= ["gmail" "proton"]
           (mapv :message-id (store/read-messages! messages-directory))))))

(deftest consumed-collection-cleanup-removes-crash-tempfile-test
  (let [workspace (temporary-directory!)
        collection-id "123e4567-e89b-42d3-a456-426614174000"
        messages-directory (str workspace "/messages/" collection-id)]
    (store/write-messages! messages-directory [{:message-id "one"}])
    (spit (str messages-directory "/.message-crash.tmp") "partial")
    (store/reclaim-collections! (str workspace "/messages") collection-id true)
    (is (false? (.exists (java.io.File. messages-directory))))))

(deftest short-channel-writes-loop-until-the-buffer-is-complete-test
  (let [buffer (java.nio.ByteBuffer/wrap
                (.getBytes "abcdef" java.nio.charset.StandardCharsets/UTF_8))
        writes (atom 0)
        short-write! (fn [_]
                       (.position buffer (inc (.position buffer)))
                       (swap! writes inc)
                       1)]
    (store/write-fully! short-write! buffer)
    (is (= 6 @writes))
    (is (zero? (.remaining buffer)))))

(deftest first-save-syncs-each-created-directory-parent-test
  (let [workspace (temporary-directory!)
        state-file (str workspace "/one/two/follow-ups.edn")
        synced (atom [])]
    (with-redefs [store/sync-directory! (fn [path]
                                          (swap! synced conj (str path)))]
      (store/save-state! state-file {:version 1}))
    (is (= [workspace (str workspace "/one") (str workspace "/one/two")] @synced))
    (reset! synced [])
    (with-redefs [store/sync-directory! (fn [path]
                                          (swap! synced conj (str path)))]
      (store/save-state! state-file {:version 2}))
    (is (= [(str workspace "/one/two")] @synced))))
