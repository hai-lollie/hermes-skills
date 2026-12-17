(ns email-reader.plugin.cli
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.pprint :as pprint]
            [email-reader.plugin.config :as config]
            [email-reader.plugin.mailbox :as mailbox])
  (:import [java.nio.file CopyOption Files StandardCopyOption]
           [java.nio.file.attribute FileAttribute PosixFilePermissions]
           [java.util UUID]))

(defn- owner-only
  "File attributes granting the given POSIX permissions at creation time."
  [permissions]
  (into-array FileAttribute [(PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString permissions))]))

(defn- private-directory!
  "Create the staging directory readable only by its owner."
  [directory]
  (let [path (.toPath (io/file directory))]
    (when-not (Files/exists path (make-array java.nio.file.LinkOption 0))
      (Files/createDirectories path (owner-only "rwx------")))
    (Files/setPosixFilePermissions path (PosixFilePermissions/fromString "rwx------"))
    directory))

(defn- write-private!
  "Write content atomically to a file only its owner can read, and answer its path."
  [file content]
  (let [target (.toPath (io/file file))
        temporary (Files/createTempFile (.getParent target) ".collect-" ".tmp" (owner-only "rw-------"))]
    (try
      (spit (.toFile temporary) content)
      (Files/move temporary target (into-array CopyOption [StandardCopyOption/ATOMIC_MOVE]))
      (str target)
      (finally
        (Files/deleteIfExists temporary)))))

(defn- collection
  "Collect from the configured provider, staging the agent's MCP file into its descriptor."
  [settings {:keys [provider staged-file query-terms sort max-envelopes max-pages page-token
                    after-envelope-id after-message-id until-message-id]}]
  (let [settings (cond-> settings
                   staged-file (assoc-in [:providers provider :staged-file] staged-file))
        {:keys [descriptor] :as configured} (config/configured-provider settings provider)]
    (mailbox/collect! (:provider configured) descriptor
                      {:query-terms (vec query-terms)
                       :sort (or sort :newest-first)
                       :max-envelopes (or max-envelopes 500)
                       :max-pages (or max-pages 100)
                       :page-token page-token
                       :after-envelope-id after-envelope-id
                       :after-message-id after-message-id
                       :until-message-id until-message-id})))

(defn- output-path
  "The absolute output file: relative names resolve inside the staging directory."
  [directory output provider]
  (let [target (or output (str (name provider) "-" (UUID/randomUUID) ".json"))]
    (str (.normalize (.toAbsolutePath (.resolve (.toPath (io/file directory)) ^String target))))))

(defn- same-file?
  "True when two paths name the same file once made absolute."
  [left right]
  (and left right
       (= (.normalize (.toAbsolutePath (.toPath (io/file left))))
          (.normalize (.toAbsolutePath (.toPath (io/file right)))))))

(defn- collect!
  "Write a collection to a private file and answer a content-free summary."
  [{:keys [provider staged-file output] :as options}]
  (try
    (let [settings (config/settings! (or (:config options) "config.edn"))
          directory (private-directory! (:staging-dir settings))
          target (output-path directory output provider)]
      (when (same-file? target staged-file)
        (throw (ex-info "Output must differ from the staged file" {})))
      (let [collected (collection settings options)
            written (write-private! target (json/write-str collected))]
        {:provider provider
         :output written
         :messages (count (:messages collected))
         :gaps (:gaps collected)
         :resume (:resume collected)
         :anchor-reached? (:anchor-reached? collected)
         :history-exhausted? (:history-exhausted? collected)}))
    (finally
      (when staged-file
        (io/delete-file staged-file true)))))

(defn main!
  "Run one email-reader command and print its summary. Commands: :collect."
  [{:keys [command] :as options}]
  (let [summary (case command
                  :collect (collect! options))]
    (pprint/pprint summary)
    summary))
