(ns newsletter-unsubscribe.campaign-store-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is use-fixtures]]
            [newsletter-unsubscribe.plugin.campaign-store :as store]
            [newsletter-unsubscribe.workspace :as workspace])
  (:import [java.nio.file AtomicMoveNotSupportedException Files LinkOption]
           [java.nio.file.attribute FileAttribute PosixFilePermissions]))

(defn- temporary-directory!
  "Create an isolated store test workspace."
  []
  (workspace/workspace! "newsletter-store-test"))

(use-fixtures :once workspace/delete-workspaces-fixture)

(deftest appended-messages-follow-every-numbered-file-test
  (let [messages-directory (str (temporary-directory!) "/messages")]
    (store/write-messages! messages-directory [{:id "first"}])
    (spit (str messages-directory "/999999.json") "{\"id\":\"last-six-digit\"}")
    (store/append-messages! messages-directory [{:id "seven-digit"}])
    (store/append-messages! messages-directory [{:id "after-seven-digit"}])
    (is (= #{"first" "last-six-digit" "seven-digit" "after-seven-digit"}
           (set (map :id (store/read-messages! messages-directory)))))))

(deftest concurrent-state-updates-are-serialized-test
  (let [state-file (str (temporary-directory!) "/campaigns.edn")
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
        state-file (str workspace "/campaigns.edn")]
    (store/save-state! state-file {:version 1})
    (with-redefs [store/atomic-move! (fn [_ _]
                                       (throw (AtomicMoveNotSupportedException.
                                               "source" "target" "unsupported")))]
      (is (thrown? clojure.lang.ExceptionInfo
                   (store/save-state! state-file {:version 2}))))
    (is (= {:version 1} (store/read-state! state-file)))
    (is (= ["campaigns.edn"] (vec (sort (.list (java.io.File. workspace))))))))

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
        state-file (str workspace "/one/two/campaigns.edn")
        synced (atom [])]
    (with-redefs [store/sync-directory! (fn [path]
                                          (swap! synced conj (str path)))]
      (store/save-state! state-file {:version 1}))
    (is (every? (set @synced) [workspace (str workspace "/one") (str workspace "/one/two")]))
    (reset! synced [])
    (with-redefs [store/sync-directory! (fn [path]
                                          (swap! synced conj (str path)))]
      (store/save-state! state-file {:version 2}))
    (is (= [(str workspace "/one/two")] @synced))))

(deftest interrupted-directory-sync-is-retried-on-both-initialization-paths-test
  (doseq [write-state! [(fn [state-file]
                          (store/save-state! state-file {:version 1}))
                        (fn [state-file]
                          (store/with-state-lock! state-file
                            (fn [] (store/save-state! state-file {:version 1}))))]]
    (let [workspace (temporary-directory!)
          state-file (str workspace "/one/two/campaigns.edn")
          failed-once? (atom false)
          retry-synced (atom [])]
      (with-redefs [store/sync-directory!
                    (fn [path]
                      (when (and (= (str path) (str workspace "/one"))
                                 (compare-and-set! failed-once? false true))
                        (throw (java.io.IOException. "simulated parent sync failure"))))]
        (is (thrown? java.io.IOException (write-state! state-file))))
      (with-redefs [store/sync-directory!
                    (fn [path] (swap! retry-synced conj (str path)))]
        (write-state! state-file))
      (is (every? (set @retry-synced) [workspace (str workspace "/one")]))
      (is (= 1 (:version (store/read-state! state-file)))))))

(deftest partial-journal-write-does-not-poison-retry-test
  (let [workspace (temporary-directory!)
        state-file (str workspace "/one/two/campaigns.edn")
        original-write-fully! store/write-fully!
        first-write? (atom true)]
    (with-redefs [store/write-fully!
                  (fn [write! buffer]
                    (if (compare-and-set! first-write? true false)
                      (do
                        (.limit buffer 1)
                        (write! buffer)
                        (throw (java.io.IOException. "simulated journal crash")))
                      (original-write-fully! write! buffer)))]
      (is (thrown? java.io.IOException (store/save-state! state-file {:version 1}))))
    (store/save-state! state-file {:version 2})
    (is (= 2 (:version (store/read-state! state-file))))))

(deftest concurrent-first-initialization-does-not-observe-a-partial-journal-test
  (let [workspace (temporary-directory!)
        state-file (str workspace "/one/two/campaigns.edn")
        original-write-fully! store/write-fully!
        original-pending-journals! @#'store/pending-journals!
        writer-started (promise)
        finish-writer (promise)
        second-read (promise)
        first-write? (atom true)
        pending-reads (atom 0)]
    (with-redefs-fn
      {#'store/write-fully!
       (fn [write! buffer]
         (when (compare-and-set! first-write? true false)
           (.limit buffer 1)
           (write! buffer)
           (deliver writer-started true)
           @finish-writer
           (.limit buffer (.capacity buffer)))
         (original-write-fully! write! buffer))
       #'store/pending-journals!
       (fn [directory existing-root]
         (try
           (original-pending-journals! directory existing-root)
           (finally
             (when (= 2 (swap! pending-reads inc))
               (deliver second-read true)))))}
      (fn []
        (let [first-save (future (store/save-state! state-file {:version 1}))]
          (deref writer-started 5000 ::timeout)
          (let [second-save (future (store/save-state! state-file {:version 2}))]
            (deref second-read 5000 ::timeout)
            (deliver finish-writer true)
            (is (map? (deref first-save 5000 ::timeout)))
            (is (map? (deref second-save 5000 ::timeout)))))))
    (is (#{1 2} (:version (store/read-state! state-file))))))

(deftest journal-disappearing-between-check-and-read-is-tolerated-test
  (let [workspace (temporary-directory!)
        directory (java.io.File. workspace "one/two")
        journal-name (@#'store/journal-name directory)
        journal (java.io.File. workspace journal-name)
        original-slurp clojure.core/slurp]
    (spit journal (pr-str {:directory (.getAbsolutePath directory)
                           :directories [(.getAbsolutePath directory)]}))
    (with-redefs [clojure.core/slurp
                  (fn [target]
                    (when (= target journal)
                      (Files/deleteIfExists (.toPath journal)))
                    (original-slurp target))]
      (is (empty? (@#'store/pending-journals! directory (java.io.File. workspace)))))))

(deftest sibling-save-recovers-an-unfinished-shared-ancestor-sync-test
  (let [workspace (temporary-directory!)
        first-state-file (str workspace "/shared/a/campaigns.edn")
        sibling-state-file (str workspace "/shared/b/campaigns.edn")
        workspace-syncs (atom 0)
        sibling-synced (atom [])]
    (with-redefs [store/sync-directory!
                  (fn [path]
                    (when (and (= (str path) workspace)
                               (= 2 (swap! workspace-syncs inc)))
                      (throw (java.io.IOException. "simulated shared ancestor failure"))))]
      (is (thrown? java.io.IOException
                   (store/save-state! first-state-file {:version 1}))))
    (with-redefs [store/sync-directory!
                  (fn [path] (swap! sibling-synced conj (str path)))]
      (store/save-state! sibling-state-file {:version 1}))
    (is (some #{workspace} @sibling-synced))
    (is (= 1 (:version (store/read-state! sibling-state-file))))))

(deftest journal-recovery-cannot-change-unrelated-path-permissions-test
  (let [workspace (temporary-directory!)
        directory (java.io.File. workspace "shared/a")
        state-file (str directory "/campaigns.edn")
        victim (java.io.File. workspace "victim")
        journal (java.io.File. workspace (@#'store/journal-name directory))
        public-permissions (java.nio.file.attribute.PosixFilePermissions/fromString "rwxr-xr-x")]
    (Files/createDirectory (.toPath victim) (make-array FileAttribute 0))
    (Files/setPosixFilePermissions (.toPath victim) public-permissions)
    (spit journal (pr-str {:directory (.getAbsolutePath directory)
                           :directories [(.getAbsolutePath victim)]}))
    (store/save-state! state-file {:version 1})
    (is (= (set (map str public-permissions))
           (set (map str (Files/getPosixFilePermissions
                          (.toPath victim) (make-array java.nio.file.LinkOption 0))))))))

(deftest initialization-refuses-an-untrusted-journal-directory-test
  (let [workspace (temporary-directory!)
        state-file (str workspace "/one/campaigns.edn")]
    (Files/setPosixFilePermissions (.toPath (java.io.File. workspace))
                                   (java.nio.file.attribute.PosixFilePermissions/fromString "rwxrwxrwx"))
    (is (thrown? clojure.lang.ExceptionInfo
                 (store/save-state! state-file {:version 1})))))

(defn- permissions
  "The POSIX permission string of one path."
  [path]
  (PosixFilePermissions/toString
   (Files/getPosixFilePermissions (.toPath (io/file path)) (make-array LinkOption 0))))

(defn- journals
  "Names of the initialization journals left in a directory."
  [directory]
  (filterv #(str/starts-with? % ".newsletter-init-") (.list (io/file directory))))

(defn- interrupt-shared-ancestor-sync!
  "Leave an unfinished journal in the workspace by failing the save's second sync there."
  [workspace state-file]
  (let [workspace-syncs (atom 0)]
    (with-redefs [store/sync-directory!
                  (fn [path]
                    (when (and (= (str path) workspace) (= 2 (swap! workspace-syncs inc)))
                      (throw (java.io.IOException. "simulated shared ancestor failure"))))]
      (is (thrown? java.io.IOException (store/save-state! state-file {:version 1}))))))

(deftest state-lock-and-journal-files-are-private-without-execute-permission-test
  (let [workspace (temporary-directory!)
        state-file (str workspace "/one/campaigns.edn")
        atomic-move! @#'store/atomic-move!
        published (atom {})]
    (with-redefs [store/atomic-move! (fn [temporary target]
                                       (swap! published assoc (str (.getParent target)) (permissions (str temporary)))
                                       (atomic-move! temporary target))]
      (store/with-state-lock! state-file #(store/save-state! state-file {:version 1})))
    (is (= {workspace "rw-------" (str workspace "/one") "rw-------"} @published))
    (is (= ["rw-------" "rw-------"]
           (mapv permissions [state-file (str state-file ".lock")])))))

(deftest a-finished-recovery-removes-its-own-journal-test
  (let [workspace (temporary-directory!)
        state-file (str workspace "/one/campaigns.edn")]
    (interrupt-shared-ancestor-sync! workspace state-file)
    (is (= 1 (count (journals workspace))))
    (store/save-state! state-file {:version 2})
    (is (= [] (journals workspace)))))

(deftest folders-created-beside-an-unfinished-sibling-are-private-test
  (let [workspace (temporary-directory!)]
    (interrupt-shared-ancestor-sync! workspace (str workspace "/shared/a/campaigns.edn"))
    (store/save-state! (str workspace "/shared/b/deep/campaigns.edn") {:version 1})
    (is (= ["rwx------" "rwx------" "rwx------"]
           (mapv #(permissions (str workspace %)) ["/shared" "/shared/b" "/shared/b/deep"])))))

(deftest a-vanished-journal-directory-is-not-trusted-test
  (is (false? (@#'store/trusted-directory? (io/file (temporary-directory!) "vanished")))))

(deftest only-json-files-are-read-and-deleted-as-messages-test
  (let [messages-directory (str (temporary-directory!) "/messages")]
    (store/append-messages! messages-directory [{:id "first"}])
    (spit (io/file messages-directory "notes.txt") "not a message")
    (.mkdir (io/file messages-directory "folder.json"))
    (is (= "rw-------" (permissions (str messages-directory "/000000.json"))))
    (is (= [{:id "first"}] (store/read-messages! messages-directory)))
    (store/delete-messages! messages-directory)
    (is (= #{"notes.txt" "folder.json"} (set (.list (io/file messages-directory)))))))

(deftest staged-messages-keep-their-header-names-as-text-test
  (let [messages-directory (str (temporary-directory!) "/messages")
        messages [{:id "with-headers" :headers {"list-unsubscribe" "<https://example.com/leave>"}}
                  {:id "without-headers"}]]
    (store/write-messages! messages-directory messages)
    (is (= messages (store/read-messages! messages-directory)))))
