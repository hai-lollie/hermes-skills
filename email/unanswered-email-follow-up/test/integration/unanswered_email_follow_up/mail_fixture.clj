(ns unanswered-email-follow-up.mail-fixture
  (:require [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute PosixFilePermissions]))

(def ^:private created-workspaces
  "Temporary directories created by the running tests, deleted after each test."
  (atom []))

(defn workspace!
  "Create a throwaway directory that the cleanup fixture deletes after the test."
  [prefix]
  (let [workspace (str (Files/createTempDirectory prefix (make-array FileAttribute 0)))]
    (swap! created-workspaces conj workspace)
    workspace))

(defn delete-workspace!
  "Restore owner permissions and delete one directory tree."
  [workspace]
  (let [root (io/file workspace)]
    (doseq [file (file-seq root)]
      (.setWritable file true true)
      (.setReadable file true true)
      (.setExecutable file true true))
    (doseq [file (reverse (file-seq root))]
      (io/delete-file file true))))

(defn delete-workspaces
  "Test fixture deleting every workspace created during the wrapped test."
  [test-fn]
  (try
    (test-fn)
    (finally
      (let [[workspaces _] (reset-vals! created-workspaces [])]
        (run! delete-workspace! workspaces)))))

(defn reader-config!
  "Write a synthetic email-reader config beside the skill config and return its path."
  [config-file reader-providers]
  (let [reader-file (io/file (.getParentFile (io/file config-file)) "email-reader/config.edn")]
    (io/make-parents reader-file)
    (spit reader-file (pr-str {:providers reader-providers
                               :himalaya {:command "himalaya" :timeout-ms 120000 :page-size 50}
                               :retry {:attempts 1}}))
    (str reader-file)))

(defn configure-mail!
  "Write a test's mailboxes into the reader config and its mail settings into config-file."
  [config-file {:keys [providers own-addresses query-terms lookback-days]}]
  (let [reader-file (reader-config! config-file
                                    (into {} (map (fn [descriptor]
                                                    [(:id descriptor)
                                                     (dissoc descriptor :id :max-pages :max-envelopes)]))
                                          providers))
        settings (if (.exists (io/file config-file)) (edn/read-string (slurp config-file)) {})
        mail (cond-> {:reader-config reader-file
                      :providers (mapv :id providers)
                      :query-terms (vec query-terms)}
               lookback-days (assoc :lookback-days lookback-days)
               (some :max-pages providers) (assoc :max-pages (some :max-pages providers))
               (some :max-envelopes providers) (assoc :max-envelopes (some :max-envelopes providers)))]
    (spit config-file (pr-str (assoc settings :mail mail :own-addresses (vec own-addresses))))))

(defn mail-identity
  "The configured mailboxes, query terms and own addresses that a fingerprint covers."
  [config-file]
  (let [settings (edn/read-string (slurp config-file))
        reader (edn/read-string (slurp (get-in settings [:mail :reader-config])))]
    {:providers (mapv (fn [provider-id]
                        (assoc (get-in reader [:providers provider-id]) :id provider-id))
                      (get-in settings [:mail :providers]))
     :query-terms (get-in settings [:mail :query-terms])
     :own-addresses (:own-addresses settings)}))

(defn staged-file!
  "Write a private staged MCP file holding the given search pages and message reads."
  [path staged]
  (let [file (io/file path)]
    (io/delete-file file true)
    (Files/createFile (.toPath file)
                      (into-array FileAttribute [(PosixFilePermissions/asFileAttribute
                                                  (PosixFilePermissions/fromString "rw-------"))]))
    (spit file (json/write-str staged))))
