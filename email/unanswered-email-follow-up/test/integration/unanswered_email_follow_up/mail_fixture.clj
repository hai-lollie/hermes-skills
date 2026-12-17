(ns unanswered-email-follow-up.mail-fixture
  (:require [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str])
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
  ([config-file reader-providers]
   (reader-config! config-file reader-providers "himalaya"))
  ([config-file reader-providers himalaya-command]
   (let [reader-file (io/file (.getParentFile (io/file config-file)) "email-reader/config.edn")]
     (io/make-parents reader-file)
     (spit reader-file (pr-str {:providers reader-providers
                                :himalaya {:command himalaya-command :timeout-ms 120000 :page-size 50}
                                :retry {:attempts 1}}))
     (str reader-file))))

(defn configure-mail!
  "Write a test's mailboxes into the reader config and its mail settings into config-file."
  [config-file {:keys [providers own-addresses query-terms lookback-days himalaya-command]}]
  (let [reader-file (reader-config! config-file
                                    (into {} (map (fn [descriptor]
                                                    [(:id descriptor)
                                                     (dissoc descriptor :id :max-pages :max-envelopes)]))
                                          providers)
                                    (or himalaya-command "himalaya"))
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

(def ^:private stand-in-himalaya
  "A stand-in himalaya CLI: logs argv, prints the staged reply for the call, exits as staged."
  (str/join "\n"
            ["#!/bin/sh"
             "here=$(dirname \"$0\")"
             "printf '%s\\n' \"$*\" >> \"$here/himalaya-calls.log\""
             "case \"$1\" in"
             "  envelope) reply=search-1; prev=''; for arg in \"$@\"; do"
             "      [ \"$prev\" = '--page-token' ] && reply=\"search-$arg\"; prev=\"$arg\"; done ;;"
             "  message) for arg in \"$@\"; do reply=\"read-$arg\"; done ;;"
             "esac"
             "cat \"$here/$reply.json\""
             "[ -f \"$here/$reply.exit\" ] && exit \"$(cat \"$here/$reply.exit\")\""
             "exit 0"
             ""]))

(defn fake-himalaya!
  "Install the stand-in himalaya CLI in the workspace and answer its path."
  [workspace]
  (let [command (io/file workspace "fake-himalaya")]
    (spit command stand-in-himalaya)
    (.setExecutable command true true)
    (str command)))

(defn himalaya-reply!
  "Stage the JSON the stand-in himalaya prints for one call, and the exit status it returns."
  ([workspace call-name payload]
   (himalaya-reply! workspace call-name payload 0))
  ([workspace call-name payload exit-status]
   (let [exit-file (io/file workspace (str call-name ".exit"))]
     (spit (io/file workspace (str call-name ".json")) (json/write-str payload))
     (if (zero? exit-status)
       (io/delete-file exit-file true)
       (spit exit-file (str exit-status))))))

(defn himalaya-calls
  "The argv lines the stand-in himalaya received, in order."
  [workspace]
  (let [log (io/file workspace "himalaya-calls.log")]
    (if (.exists log) (str/split-lines (slurp log)) [])))
