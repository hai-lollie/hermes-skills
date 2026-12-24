(ns proton-drive.plugin.drive-cli
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [proton-drive.logic.drive-cli :as drive-cli]
            [proton-drive.plugin.handler :as handler])
  (:import [java.nio.file Files StandardCopyOption]
           [java.nio.file.attribute FileAttribute PosixFilePermissions]))

(def ^:private owner-only (PosixFilePermissions/fromString "rwx------"))

(defn- private-workspace!
  "Create an owner-only transfer directory inside the staging folder, or the system temp."
  [{:keys [staging-dir]}]
  (let [owner-only-attribute (into-array FileAttribute [(PosixFilePermissions/asFileAttribute owner-only)])]
    (if staging-dir
      (let [staging-path (.toPath (io/file staging-dir))]
        (Files/createDirectories staging-path owner-only-attribute)
        (Files/setPosixFilePermissions staging-path owner-only)
        (str (Files/createTempDirectory staging-path "transfer" owner-only-attribute)))
      (str (Files/createTempDirectory "proton-drive-cli" owner-only-attribute)))))

(defn- remove-workspace!
  "Delete a staging directory and everything inside it, refusing to leave a copy behind."
  [workspace]
  (try
    (doseq [entry (reverse (file-seq (io/file workspace)))]
      (io/delete-file entry))
    (catch java.io.IOException failure
      (throw (ex-info "A Drive CLI transfer workspace could not be removed"
                      {:reason :workspace-not-removed :workspaces [workspace]}
                      failure)))))

(defn- rethrow-after-cleanup!
  "Rethrow a work failure, naming every workspace that may still be on disk."
  [workspace failure]
  (let [leftover (fn [cause]
                   (ex-info (ex-message failure)
                            (update (ex-data failure) :workspaces (fnil conj []) workspace)
                            cause))]
    (when (= :cleanup-failed (:reason (ex-data failure)))
      (throw (leftover failure)))
    (try
      (remove-workspace! workspace)
      (catch clojure.lang.ExceptionInfo cleanup
        (throw (doto (leftover failure) (.addSuppressed cleanup)))))
    (throw failure)))

(defn- with-workspace!
  "Run work in a private workspace; keep it only while a command may still write to it."
  [settings work]
  (let [workspace (private-workspace! settings)
        outcome (try
                  (work workspace)
                  (catch Exception failure
                    (rethrow-after-cleanup! workspace failure)))]
    (remove-workspace! workspace)
    outcome))

(defn- run-drive!
  "Run one Drive CLI command, refusing when the CLI is missing or signed out."
  [{:keys [credentials-store]} run-command! arguments]
  (let [outcome (run-command! {:arguments arguments
                               :environment {"PROTON_DRIVE_CREDENTIALS_STORE" credentials-store}})]
    (when (and (not (zero? (:exit outcome))) (not (drive-cli/missing-node? outcome))
               (or (= 127 (:exit outcome)) (re-find #"(?i)log ?in" (str (:err outcome) (:out outcome)))))
      (throw (ex-info "Proton Drive CLI is unavailable" {:reason :drive-cli-unavailable :exit (:exit outcome)})))
    outcome))

(defn- node!
  "Read one Drive node's JSON, or nil when the node is absent."
  [settings run-command! cli-path]
  (let [outcome (run-drive! settings run-command! ["filesystem" "info" "--json" cli-path])]
    (cond
      (zero? (:exit outcome)) (json/read-str (:out outcome))
      (drive-cli/missing-node? outcome) nil
      :else (throw (ex-info "Proton Drive CLI could not read the node"
                            {:reason :drive-cli-failed :exit (:exit outcome)})))))

(defn- download-into!
  "Download one remote file through an empty private folder, taking the single file written."
  [settings run-command! cli-path local-path]
  (with-workspace! settings
    (fn [workspace]
      (let [outcome (run-drive! settings run-command!
                                ["filesystem" "download" "--json" "-f" "remove" cli-path
                                 (drive-cli/literal-local-path workspace)])
            [staged & others] (.listFiles (io/file workspace))]
        (when-not (and (zero? (:exit outcome)) staged (empty? others) (.isFile ^java.io.File staged))
          (throw (ex-info "Proton Drive CLI download failed" {:reason :download-failed :exit (:exit outcome)})))
        (Files/move (.toPath staged) (.toPath (io/file local-path))
                    (into-array StandardCopyOption [StandardCopyOption/REPLACE_EXISTING]))
        local-path))))

(defn- remote-sha256!
  "Fingerprint a remote file by downloading it into a private workspace."
  [settings run-command! cli-path]
  (with-workspace! settings
    #(handler/file-sha256! (download-into! settings run-command! cli-path (str % "/remote-copy")))))

(defn- folder-present!
  "Tell whether a Drive path holds a folder, refusing when a file occupies it."
  [settings run-command! cli-path relative-path]
  (when-let [node (node! settings run-command! cli-path)]
    (when-not (= :folder (:type (drive-cli/node-metadata node)))
      (throw (ex-info "A file occupies the Drive folder path" {:reason :folder-conflict :path relative-path})))
    true))

(defn- ensure-folders!
  "Create each absent folder of a Drive path, parent first, refusing files in the way."
  [{:keys [remote-prefix] :as settings} run-command! folder-path]
  (doseq [segments (rest (reductions conj [] (str/split folder-path #"/")))
          :let [relative-path (str/join "/" segments)
                cli-path (drive-cli/cli-path remote-prefix relative-path)]
          :when (not (folder-present! settings run-command! cli-path relative-path))]
    (run-drive! settings run-command!
                ["filesystem" "create-folder" "--json"
                 (drive-cli/cli-path remote-prefix (str/join "/" (butlast segments))) (last segments)])
    (when-not (folder-present! settings run-command! cli-path relative-path)
      (throw (ex-info "Proton Drive folder was not created" {:reason :folder-unverified :path folder-path}))))
  {:action :created-or-present :path folder-path})

(defn- store!
  "Upload a local file under its planned remote name and verify the stored size."
  [{:keys [remote-prefix override] :as settings} run-command! local-path remote-path]
  (let [planned-name (last (str/split remote-path #"/"))
        cli-path (drive-cli/cli-path remote-prefix remote-path)
        local-size (.length (io/file local-path))]
    (with-workspace! settings
      (fn [workspace]
        (let [staged (io/file workspace planned-name)]
          (Files/copy (.toPath (io/file local-path)) (.toPath staged) (make-array StandardCopyOption 0))
          (let [{:keys [exit out]} (run-drive! settings run-command!
                                               (drive-cli/upload-request
                                                (str staged)
                                                (subs cli-path 0 (str/last-index-of cli-path "/"))
                                                override))
                summary (when (zero? exit) (json/read-str out))
                metadata (some-> (node! settings run-command! cli-path) drive-cli/node-metadata)]
            (if (and (drive-cli/upload-transferred? summary) (= local-size (:size metadata)))
              (assoc metadata :verified true)
              (throw (ex-info "Proton Drive upload could not be verified"
                              {:reason :upload-unverified :remote-path remote-path})))))))))

(defn drive-cli-effects!
  "Build the handler's Drive effects over the Proton Drive CLI and an injected runner."
  [{:keys [remote-prefix override] :as settings} run-command!]
  {:list-files! (fn [folder-path]
                  (let [request ["filesystem" "list" "--json" (drive-cli/cli-path remote-prefix folder-path)]]
                    (drive-cli/listing (json/read-str (:out (run-drive! settings run-command! request))))))
   :ensure-folders! (fn [folder-path] (ensure-folders! settings run-command! folder-path))
   :remote-metadata! (fn [remote-path]
                       (let [cli-path (drive-cli/cli-path remote-prefix remote-path)]
                         (if-let [node (node! settings run-command! cli-path)]
                           (let [metadata (drive-cli/node-metadata node)]
                             (if (and override (= :file (:type metadata)))
                               (assoc metadata :sha256 (remote-sha256! settings run-command! cli-path))
                               metadata))
                           {:exists? false})))
   :store! (fn [local-path remote-path] (store! settings run-command! local-path remote-path))
   :download! (fn [remote-path local-path]
                (download-into! settings run-command! (drive-cli/cli-path remote-prefix remote-path) local-path))})
