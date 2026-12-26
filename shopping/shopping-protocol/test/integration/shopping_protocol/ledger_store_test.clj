(ns shopping-protocol.ledger-store-test
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is use-fixtures]]
            [shopping-protocol.plugin.ledger-store :as ledger-store])
  (:import [java.nio.file Files LinkOption]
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

(deftest a-ledger-that-does-not-exist-yet-is-empty
  (is (= [] (ledger-store/entries! (str *workspace* "/missing/ledger.edn")))))

(deftest recorded-purchases-are-read-back-in-order
  (let [file (str *workspace* "/ledger/ledger.edn")]
    (ledger-store/record! file entry)
    (ledger-store/record! file (assoc entry :amount 20.00M))
    (is (= [entry (assoc entry :amount 20.00M)] (ledger-store/entries! file)))))

(deftest the-ledger-and-its-folder-are-private-to-the-user
  (let [file (str *workspace* "/ledger/ledger.edn")]
    (ledger-store/record! file entry)
    (is (= ["rwx------" "rw-------"] [(permissions (str *workspace* "/ledger")) (permissions file)]))))

(deftest an-existing-folder-chosen-by-the-user-keeps-its-permissions
  (let [folder (str *workspace* "/shared")]
    (Files/createDirectories (.toPath (io/file folder))
                             (into-array FileAttribute [(PosixFilePermissions/asFileAttribute
                                                         (PosixFilePermissions/fromString "rwxr-xr-x"))]))
    (ledger-store/record! (str folder "/ledger.edn") entry)
    (is (= ["rwxr-xr-x" "rw-------"] [(permissions folder) (permissions (str folder "/ledger.edn"))]))))

(deftest the-ledger-stays-plain-edn
  (let [file (str *workspace* "/ledger.edn")]
    (ledger-store/record! file entry)
    (is (= [entry] (edn/read-string (slurp file))))))

(deftest a-ledger-that-is-not-a-list-of-purchases-is-refused
  (let [file (str *workspace* "/ledger.edn")]
    (spit file "{:not \"a vector\"}")
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"ledger" (ledger-store/entries! file)))))
