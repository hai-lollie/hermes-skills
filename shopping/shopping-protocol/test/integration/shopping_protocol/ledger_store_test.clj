(ns shopping-protocol.ledger-store-test
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [shopping-protocol.plugin.ledger-store :as ledger-store])
  (:import [java.nio.channels FileChannel]
           [java.nio.file Files LinkOption OpenOption StandardOpenOption]
           [java.nio.file.attribute FileAttribute PosixFilePermissions]))

(def ^:dynamic *workspace* nil)

(defn- delete-tree!
  "Delete a directory and everything below it."
  [root]
  (doseq [file (reverse (file-seq (io/file root)))]
    (io/delete-file file true)))

(use-fixtures :each
  (fn [test]
    (let [root (str (Files/createTempDirectory "shopping-protocol-ledger" (make-array FileAttribute 0)))]
      (try
        (binding [*workspace* root] (test))
        (finally (delete-tree! root))))))

(defn- permissions
  "The POSIX permission string of a path."
  [path]
  (PosixFilePermissions/toString (Files/getPosixFilePermissions (.toPath (io/file path)) (make-array LinkOption 0))))

(def ^:private entry
  {:at "2026-12-26T12:00:00-03:00" :card-ending "0000" :amount 10.00M :currency "BRL" :site "shop.example"})

(defn- record!
  "Append one line to the ledger through a ledger change and return the entries written."
  ([file line] (record! file line {}))
  ([file line options]
   (ledger-store/change! file (fn [entries] (let [updated (conj entries line)] {:outcome updated :entries updated}))
                         options)))

(deftest a-change-without-new-entries-writes-nothing
  (let [file (str *workspace* "/ledger/ledger.edn")]
    (is (= :nothing-to-write (ledger-store/change! file (constantly {:outcome :nothing-to-write}))))
    (is (not (.exists (io/file file))))
    (record! file entry)
    (is (= :nothing-to-write (ledger-store/change! file (constantly {:outcome :nothing-to-write}))))
    (is (= [entry] (ledger-store/entries! file)))))

(deftest a-change-sees-the-entries-already-recorded
  (let [file (str *workspace* "/ledger/ledger.edn")]
    (record! file entry)
    (is (= [entry] (ledger-store/change! file (fn [entries] {:outcome entries}))))))

(deftest lines-with-a-kind-and-purchase-id-are-read-back
  (let [file (str *workspace* "/ledger/ledger.edn")
        line (assoc entry :kind :purchase :purchase-id "order-1")]
    (record! file line)
    (is (= [line] (ledger-store/entries! file)))))

(deftest a-ledger-that-does-not-exist-yet-is-empty
  (is (= [] (ledger-store/entries! (str *workspace* "/missing/ledger.edn")))))

(deftest recorded-purchases-are-read-back-in-order
  (let [file (str *workspace* "/ledger/ledger.edn")]
    (record! file entry)
    (record! file (assoc entry :amount 20.00M))
    (is (= [entry (assoc entry :amount 20.00M)] (ledger-store/entries! file)))))

(deftest the-ledger-and-its-folder-are-private-to-the-user
  (let [file (str *workspace* "/ledger/ledger.edn")]
    (record! file entry)
    (is (= ["rwx------" "rw-------"] [(permissions (str *workspace* "/ledger")) (permissions file)]))))

(deftest an-existing-folder-chosen-by-the-user-keeps-its-permissions
  (let [folder (str *workspace* "/shared")]
    (Files/createDirectories (.toPath (io/file folder))
                             (into-array FileAttribute [(PosixFilePermissions/asFileAttribute
                                                         (PosixFilePermissions/fromString "rwxr-xr-x"))]))
    (record! (str folder "/ledger.edn") entry)
    (is (= ["rwxr-xr-x" "rw-------"] [(permissions folder) (permissions (str folder "/ledger.edn"))]))))

(deftest the-ledger-stays-plain-edn
  (let [file (str *workspace* "/ledger.edn")]
    (record! file entry)
    (is (= [entry] (edn/read-string (slurp file))))))

(deftest concurrent-purchases-are-all-recorded
  (let [file (str *workspace* "/ledger/ledger.edn")
        writers (mapv #(future (record! file (assoc entry :amount (bigdec %)))) (range 1 21))]
    (run! deref writers)
    (is (= (range 1 21) (sort (map #(long (:amount %)) (ledger-store/entries! file)))))))

(deftest the-ledger-lock-file-is-private-to-the-user
  (let [file (str *workspace* "/ledger/ledger.edn")]
    (record! file entry)
    (is (= "rw-------" (permissions (str file ".lock"))))))

(defn- set-permissions!
  "Set the POSIX permissions of a path from a string such as rw-------."
  [path permission-string]
  (Files/setPosixFilePermissions (.toPath (io/file path)) (PosixFilePermissions/fromString permission-string)))

(defn- with-permissions!
  "Run work while a path has the given permissions, restoring the old ones afterwards."
  [path permission-string work]
  (let [before (permissions path)]
    (set-permissions! path permission-string)
    (try (work) (finally (set-permissions! path before)))))

(deftest a-ledger-lock-or-folder-the-user-may-not-open-is-named-as-such
  (let [folder (str *workspace* "/ledger")
        file (str folder "/ledger.edn")]
    (record! file entry)
    (doseq [[path permission-string] [[(str file ".lock") "---------"] [file "---------"] [folder "r-x------"]]]
      (testing (str (.getName (io/file path)) " " permission-string)
        (with-permissions! path permission-string
          #(is (= {:reason :ledger-access-denied}
                  (try (record! file entry) nil
                       (catch clojure.lang.ExceptionInfo refused (ex-data refused))))))))
    (is (= [entry] (ledger-store/entries! file)))))

(deftest a-ledger-folder-that-cannot-be-searched-is-denied-never-read-as-empty
  (let [folder (str *workspace* "/ledger")
        file (str folder "/ledger.edn")]
    (record! file entry)
    (doseq [permission-string ["---------" "rw-------" "r--------"]]
      (testing permission-string
        (with-permissions! folder permission-string
          #(is (= {:reason :ledger-access-denied}
                  (try (ledger-store/entries! file) nil
                       (catch clojure.lang.ExceptionInfo refused (ex-data refused))))))))
    (is (= [entry] (ledger-store/entries! file)))
    (is (= [] (ledger-store/entries! (str folder "/missing.edn"))))
    (is (= [] (ledger-store/entries! (str *workspace* "/missing-folder/ledger.edn"))))))

(defn- refusal
  "The ex-data of the refusal a ledger read throws, or nil when it reads."
  [file]
  (try (ledger-store/entries! file) nil
       (catch clojure.lang.ExceptionInfo refused (ex-data refused))))

(deftest a-ledger-that-is-not-a-list-of-purchases-is-refused
  (let [file (str *workspace* "/ledger.edn")]
    (spit file "{:not \"a vector\"}")
    (is (= {:reason :invalid-ledger} (refusal file)))))

(deftest a-ledger-with-an-unusable-entry-is-refused-whole
  (let [file (str *workspace* "/ledger.edn")]
    (doseq [bad [(assoc entry :amount -10M) (assoc entry :amount "10") (assoc entry :card-ending "00")
                 (assoc entry :at "yesterday") (assoc entry :currency "brl") (assoc entry :site 42)
                 (assoc entry :site "") (dissoc entry :site) "not a map" (assoc entry :purchase-id "order-1")
                 (assoc entry :kind :gift :purchase-id "order-1")]]
      (testing (pr-str bad)
        (spit file (pr-str [entry bad]))
        (is (= {:reason :invalid-ledger} (refusal file)))))))

(deftest a-ledger-the-reader-refuses-is-an-invalid-ledger
  (let [file (str *workspace* "/ledger.edn")]
    (doseq [text ["[#=(+ 1 2)]" "[#example/tag {}]" "[{:at" "[#inst \"2026-12-26T12:00:00Z\"]"]]
      (testing text
        (spit file text)
        (is (= {:reason :invalid-ledger} (refusal file)))))))

(deftest a-ledger-where-two-lines-share-a-purchase-id-is-refused
  (let [file (str *workspace* "/ledger.edn")
        reserved (assoc entry :kind :reservation :purchase-id "order-1")]
    (spit file (pr-str [reserved (assoc reserved :kind :purchase)]))
    (is (= {:reason :invalid-ledger} (refusal file)))
    (spit file (pr-str [entry entry reserved]))
    (is (= [entry entry reserved] (ledger-store/entries! file)))))

(deftest a-purchase-is-not-added-to-an-invalid-ledger
  (let [file (str *workspace* "/ledger.edn")
        text (pr-str [(assoc entry :amount -10M)])]
    (spit file text)
    (is (thrown? clojure.lang.ExceptionInfo (record! file entry)))
    (is (= text (slurp file)))))

(defn- path-of
  "The NIO path of a file name."
  [file]
  (.toPath (io/file file)))

(deftest a-ledger-that-is-a-link-is-refused-and-its-target-left-alone
  (let [target (str *workspace* "/elsewhere.edn")
        file (str *workspace* "/ledger.edn")]
    (spit target (pr-str [entry]))
    (Files/createSymbolicLink (path-of file) (path-of target) (make-array FileAttribute 0))
    (is (= {:reason :ledger-not-a-file} (refusal file)))
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"not a regular file" (record! file entry)))
    (is (Files/isSymbolicLink (path-of file)))
    (is (= (pr-str [entry]) (slurp target)))))

(deftest a-dangling-link-is-refused-rather-than-replaced
  (let [file (str *workspace* "/ledger.edn")]
    (Files/createSymbolicLink (path-of file) (path-of (str *workspace* "/missing.edn")) (make-array FileAttribute 0))
    (is (= {:reason :ledger-not-a-file} (refusal file)))
    (is (thrown? clojure.lang.ExceptionInfo (record! file entry)))
    (is (Files/isSymbolicLink (path-of file)))))

(deftest a-ledger-that-is-a-folder-or-a-pipe-is-refused
  (let [folder (str *workspace* "/folder.edn")
        pipe (str *workspace* "/pipe.edn")]
    (.mkdir (io/file folder))
    (assert (zero? (.waitFor (.start (ProcessBuilder. ^java.util.List ["mkfifo" pipe])))))
    (doseq [file [folder pipe]]
      (is (= {:reason :ledger-not-a-file} (deref (future (refusal file)) 5000 :timed-out)) file))))

(deftest a-lock-file-that-is-a-link-or-folder-is-refused
  (let [file (str *workspace* "/ledger.edn")
        target (str *workspace* "/target")]
    (Files/createSymbolicLink (path-of (str file ".lock")) (path-of target) (make-array FileAttribute 0))
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"not a regular file" (record! file entry)))
    (is (not (.exists (io/file target))))
    (Files/delete (path-of (str file ".lock")))
    (.mkdir (io/file (str file ".lock")))
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"not a regular file" (record! file entry)))
    (is (not (.exists (io/file file))))))

(deftest a-ledger-over-five-megabytes-is-refused
  (let [file (str *workspace* "/ledger.edn")]
    (spit file (str "[]" (apply str (repeat (* 5 1024 1024) " "))))
    (is (= {:reason :invalid-ledger} (refusal file)))
    (spit file (str "[]" (apply str (repeat (- (* 5 1024 1024) 2) " "))))
    (is (= [] (ledger-store/entries! file)))))

(deftest a-ledger-nested-too-deep-for-the-reader-is-an-invalid-ledger
  (let [file (str *workspace* "/ledger.edn")]
    (spit file (str (apply str (repeat 200000 "[")) (apply str (repeat 200000 "]"))))
    (is (= {:reason :invalid-ledger} (refusal file)))))

(defn- ledger-of-size
  "Ledger entries whose EDN text is exactly the given number of characters, padded with one character."
  [size padding]
  [{:site (apply str (repeat (- size 12) padding))}])

(deftest a-change-that-would-pass-the-read-limit-is-refused-and-the-ledger-kept
  (let [file (str *workspace* "/ledger/ledger.edn")
        limit (* 5 1024 1024)]
    (record! file entry)
    (let [before (slurp file)]
      (doseq [entries [(ledger-of-size (inc limit) "x") (ledger-of-size (+ 12 (quot limit 2)) "\u00e9")]]
        (is (= {:reason :ledger-too-large}
               (try (ledger-store/change! file (constantly {:outcome :written :entries entries}))
                    (catch clojure.lang.ExceptionInfo refused (ex-data refused))))))
      (is (true? (= before (slurp file)))))))

(deftest a-change-up-to-the-read-limit-is-written
  (let [file (str *workspace* "/ledger/ledger.edn")
        limit (* 5 1024 1024)]
    (is (= :written (ledger-store/change! file (constantly {:outcome :written :entries (ledger-of-size limit "x")}))))
    (is (= limit (.length (io/file file))))))

(defn- holding-the-lock!
  "Hold the ledger's lock from another channel while work runs."
  [file work]
  (.mkdirs (.getParentFile (io/file file)))
  (with-open [channel (FileChannel/open (path-of (str file ".lock"))
                                        (into-array OpenOption [StandardOpenOption/CREATE StandardOpenOption/WRITE]))
              _ (.lock channel)]
    (work)))

(deftest a-purchase-waits-for-the-lock-and-then-gives-up-as-busy
  (let [file (str *workspace* "/ledger/ledger.edn")
        started (System/nanoTime)]
    (holding-the-lock! file
                       #(is (thrown-with-msg? clojure.lang.ExceptionInfo #"being recorded"
                                              (record! file entry {:wait-ms 300}))))
    (is (<= 300 (quot (- (System/nanoTime) started) 1000000)))
    (is (= {:reason :ledger-busy}
           (try (holding-the-lock! file #(record! file entry {:wait-ms 0}))
                (catch clojure.lang.ExceptionInfo refused (ex-data refused)))))
    (is (= [] (ledger-store/entries! file)))))

(deftest two-callers-here-give-up-within-one-wait-while-another-holds-the-lock
  (let [file (str *workspace* "/ledger/ledger.edn")
        timed (fn []
                (let [started (System/nanoTime)
                      reason (try (record! file entry {:wait-ms 400}) :recorded
                                  (catch clojure.lang.ExceptionInfo refused (:reason (ex-data refused))))]
                  [reason (quot (- (System/nanoTime) started) 1000000)]))]
    (holding-the-lock! file
                       (fn []
                         (let [results (mapv deref (mapv (fn [_] (future (timed))) (range 2)))]
                           (is (= [:ledger-busy :ledger-busy] (mapv first results)))
                           (is (every? #(< % 700) (map second results)) (pr-str results)))))
    (is (= [] (ledger-store/entries! file)))))

(deftest a-purchase-is-recorded-once-the-lock-comes-free
  (let [file (str *workspace* "/ledger/ledger.edn")
        released (promise)
        holder (future (holding-the-lock! file #(deref released 2000 nil)))]
    (Thread/sleep 200)
    (future (Thread/sleep 300) (deliver released true))
    (is (= [entry] (record! file entry {:wait-ms 5000})))
    @holder))
