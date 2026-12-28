(ns proton-drive.drive-cli-flow-test
  (:require [clojure.java.io :as io]
            [proton-drive.fake-drive :as fake-drive]
            [proton-drive.plugin.drive-cli :as drive-cli]
            [proton-drive.plugin.handler :as drive]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(def ^:private cli-settings
  {:command "proton-drive" :credentials-store "pass" :remote-prefix "/my-files" :timeout-ms 1000})

(defn- local-invoice!
  "Write a local invoice with the given content into a fresh workspace."
  [content]
  (let [workspace (str (Files/createTempDirectory "proton-drive-cli" (make-array FileAttribute 0)))
        local-path (str workspace "/download-7f3a.pdf")]
    (spit local-path content)
    {:workspace workspace :local-path local-path}))

(defn- cli-handler
  "Build a handler whose effects run against a fake Drive CLI."
  [drive calls override]
  (drive/handler {:root "Invoices" :override override}
                 (drive-cli/drive-cli-effects! (assoc cli-settings :override override)
                                               (fake-drive/fake-drive-runner! drive calls))))

(defflow new-file-is-uploaded-under-its-planned-name-and-verified-flow
  {:init #(local-invoice! "abc")}
  (flow/flow "absent folders are created, the file lands under its planned name and is verified"
             [local-path (flow/get-state :local-path)
              drive (flow/invoke #(fake-drive/drive-with {}))
              calls (flow/invoke #(atom []))
              outcome (flow/invoke #(drive/upload-file! (cli-handler drive calls false) local-path
                                                        "2026/shopping/invoice-0001.pdf"))]
             (match? {:outcome {:action :store :stored {:verified true :size 3}}
                      :stored-content (get @drive "/my-files/Invoices/2026/shopping/invoice-0001.pdf")
                      :folders (mapv @drive ["/my-files/Invoices"
                                             "/my-files/Invoices/2026"
                                             "/my-files/Invoices/2026/shopping"])}
                     {:outcome outcome
                      :stored-content {:type :file :content "abc"}
                      :folders [{:type :folder} {:type :folder} {:type :folder}]})))

(defflow upload-stages-inside-the-configured-runtime-folder-flow
  {:init #(local-invoice! "abc")}
  (flow/flow "the planned-name copy lives in the runtime folder and is removed afterwards"
             [local-path (flow/get-state :local-path)
              workspace (flow/get-state :workspace)
              staging-dir (flow/return (str workspace "/runtime/staging"))
              drive (flow/invoke #(fake-drive/drive-with {"/my-files/Invoices" {:type :folder}}))
              calls (flow/invoke #(atom []))
              _ (flow/invoke #((:store! (drive-cli/drive-cli-effects!
                                         (assoc cli-settings :override false :staging-dir staging-dir)
                                         (fake-drive/fake-drive-runner! drive calls)))
                               local-path "Invoices/invoice.pdf"))]
             (match? {:staged-under-runtime? true
                      :leftovers []
                      :staging-private? true}
                     {:staged-under-runtime? (boolean (some #(and (= "upload" (second %))
                                                                  (some (fn [argument]
                                                                          (.startsWith (str argument) staging-dir))
                                                                        %))
                                                            @calls))
                      :leftovers (vec (.list (java.io.File. staging-dir)))
                      :staging-private? (= "rwx------"
                                           (java.nio.file.attribute.PosixFilePermissions/toString
                                            (Files/getPosixFilePermissions
                                             (.toPath (java.io.File. staging-dir))
                                             (make-array java.nio.file.LinkOption 0))))})))

(defflow file-in-place-of-a-folder-is-a-conflict-flow
  (flow/flow "a file where a folder belongs is refused instead of reported as an existing folder"
             [drive (flow/invoke #(fake-drive/drive-with {"/my-files/Invoices" {:type :folder}
                                                          "/my-files/Invoices/2026" {:type :file :content "abc"}}))
              calls (flow/invoke #(atom []))
              effects (flow/return (drive-cli/drive-cli-effects! (assoc cli-settings :override false)
                                                                 (fake-drive/fake-drive-runner! drive calls)))
              refusal (flow/invoke #(try ((:ensure-folders! effects) "Invoices/2026")
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
             (match? {:refusal {:reason :folder-conflict :path "Invoices/2026"}
                      :creations []}
                     {:refusal refusal
                      :creations (filterv #(= "create-folder" (second %)) @calls)})))

(defflow folder-metadata-skips-the-checksum-download-flow
  (flow/flow "override true reads a folder's metadata without downloading it to hash"
             [drive (flow/invoke #(fake-drive/drive-with {"/my-files/Invoices" {:type :folder}}))
              calls (flow/invoke #(atom []))
              effects (flow/return (drive-cli/drive-cli-effects! (assoc cli-settings :override true)
                                                                 (fake-drive/fake-drive-runner! drive calls)))
              metadata (flow/invoke #((:remote-metadata! effects) "Invoices"))]
             (match? {:metadata {:exists? true :type :folder :name "Invoices"}
                      :has-sha256? false
                      :downloads []}
                     {:metadata metadata
                      :has-sha256? (contains? metadata :sha256)
                      :downloads (filterv #(= "download" (second %)) @calls)})))

(defflow folder-download-never-replaces-a-local-file-flow
  {:init #(local-invoice! "keep me")}
  (flow/flow "downloading a folder path is refused and leaves the local file intact"
             [local-path (flow/get-state :local-path)
              drive (flow/invoke #(fake-drive/drive-with {"/my-files/Invoices" {:type :folder}
                                                          "/my-files/Invoices/2026" {:type :folder}}))
              effects (flow/return (drive-cli/drive-cli-effects! (assoc cli-settings :override false)
                                                                 (fake-drive/fake-drive-runner! drive (atom []))))
              refusal (flow/invoke #(try ((:download! effects) "Invoices/2026" local-path)
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
             (match? {:refusal {:reason :download-failed} :local-content "keep me"}
                     {:refusal refusal :local-content (slurp local-path)})))

(defflow glob-characters-in-names-reach-drive-literally-flow
  {:init #(local-invoice! "abc")}
  (flow/flow "a planned name and a staging folder with glob characters upload and download literally"
             [local-path (flow/get-state :local-path)
              workspace (flow/get-state :workspace)
              drive (flow/invoke #(fake-drive/drive-with {"/my-files/Invoices" {:type :folder}}))
              effects (flow/return (drive-cli/drive-cli-effects!
                                    (assoc cli-settings :override false
                                           :staging-dir (str workspace "/run[x]{y}/staging"))
                                    (fake-drive/fake-drive-runner! drive (atom []))))
              stored (flow/invoke #((:store! effects) local-path "Invoices/invoice[1]*?.pdf"))
              copy-path (flow/return (str workspace "/copy.pdf"))
              _ (flow/invoke #((:download! effects) "Invoices/invoice[1]*?.pdf" copy-path))]
             (match? {:stored {:verified true :name "invoice[1]*?.pdf"}
                      :remote {:type :file :content "abc"}
                      :copy "abc"}
                     {:stored stored
                      :remote (get @drive "/my-files/Invoices/invoice[1]*?.pdf")
                      :copy (slurp copy-path)})))

(defn- refusing-runner
  "Wrap a fake Drive CLI so one action fails with the given refusal reason."
  [drive action reason]
  (let [runner (fake-drive/fake-drive-runner! drive (atom []))]
    (fn [{:keys [arguments] :as request}]
      (if (= action (second arguments))
        (throw (ex-info "Command refused" {:reason reason}))
        (runner request)))))

(defn- directories?
  "Tell for each reported path whether it is still a directory on disk."
  [paths]
  (mapv (fn [path] (.isDirectory (java.io.File. ^String path))) paths))

(defn- transfer-workspaces
  "List the transfer workspaces left in a staging folder."
  [staging-dir]
  (vec (or (.list (java.io.File. ^String staging-dir)) [])))

(defflow unconfirmed-cleanup-keeps-the-transfer-workspace-flow
  {:init #(local-invoice! "abc")}
  (flow/flow "a workspace whose writer may still run is left in place; a confirmed stop removes it"
             [local-path (flow/get-state :local-path)
              workspace (flow/get-state :workspace)
              outcomes (flow/invoke
                        #(into {}
                               (for [reason [:cleanup-failed :command-timed-out]
                                     :let [staging-dir (str workspace "/" (name reason) "/staging")
                                           drive (fake-drive/drive-with {"/my-files/Invoices" {:type :folder}})
                                           effects (drive-cli/drive-cli-effects!
                                                    (assoc cli-settings :override false :staging-dir staging-dir)
                                                    (refusing-runner drive "upload" reason))
                                           refusal (try ((:store! effects) local-path "Invoices/invoice.pdf")
                                                        (catch clojure.lang.ExceptionInfo e (ex-data e)))]]
                                 [reason {:refusal (:reason refusal)
                                          :reported (directories? (:workspaces refusal))
                                          :left (count (transfer-workspaces staging-dir))}])))]
             (match? {:cleanup-failed {:refusal :cleanup-failed :reported [true] :left 1}
                      :command-timed-out {:refusal :command-timed-out :reported [] :left 0}}
                     outcomes)))

(defflow unconfirmed-checksum-download-reports-every-kept-workspace-flow
  {:init #(local-invoice! "abc")}
  (flow/flow "a checksum download whose cleanup is unconfirmed reports both nested workspaces it keeps"
             [workspace (flow/get-state :workspace)
              staging-dir (flow/return (str workspace "/checksum/staging"))
              drive (flow/invoke #(fake-drive/drive-with {"/my-files/Invoices" {:type :folder}
                                                          "/my-files/Invoices/invoice.pdf" {:type :file
                                                                                            :content "abc"}}))
              effects (flow/invoke #(drive-cli/drive-cli-effects!
                                     (assoc cli-settings :override true :staging-dir staging-dir)
                                     (refusing-runner drive "download" :cleanup-failed)))
              refusal (flow/invoke #(try ((:remote-metadata! effects) "Invoices/invoice.pdf")
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
             (match? {:reason :cleanup-failed
                      :reported [true true]
                      :distinct? true
                      :left 2}
                     {:reason (:reason refusal)
                      :reported (directories? (:workspaces refusal))
                      :distinct? (apply distinct? (:workspaces refusal))
                      :left (count (transfer-workspaces staging-dir))})))

(defflow existing-file-is-ignored-without-uploading-flow
  {:init #(local-invoice! "abcd")}
  (flow/flow "override false leaves an existing remote file untouched"
             [local-path (flow/get-state :local-path)
              drive (flow/invoke #(fake-drive/drive-with
                                   {"/my-files/Invoices" {:type :folder}
                                    "/my-files/Invoices/2026" {:type :folder}
                                    "/my-files/Invoices/2026/invoice.pdf" {:type :file :content "abc"}}))
              calls (flow/invoke #(atom []))
              outcome (flow/invoke #(drive/upload-file! (cli-handler drive calls false) local-path "2026/invoice.pdf"))]
             (match? {:outcome {:action :ignore :reason :override-disabled}
                      :content "abc"
                      :uploads []}
                     {:outcome outcome
                      :content (:content (get @drive "/my-files/Invoices/2026/invoice.pdf"))
                      :uploads (filterv #(= "upload" (second %)) @calls)})))

(defflow identical-content-is-recognised-by-downloading-the-remote-copy-flow
  {:init #(local-invoice! "abc")}
  (flow/flow "override true compares SHA-256 of the downloaded remote copy"
             [local-path (flow/get-state :local-path)
              drive (flow/invoke #(fake-drive/drive-with
                                   {"/my-files/Invoices" {:type :folder}
                                    "/my-files/Invoices/2026" {:type :folder}
                                    "/my-files/Invoices/2026/invoice.pdf" {:type :file :content "abc"}}))
              calls (flow/invoke #(atom []))
              outcome (flow/invoke #(drive/upload-file! (cli-handler drive calls true) local-path "2026/invoice.pdf"))]
             (match? {:outcome {:action :ignore :reason :checksum-match}
                      :uploads []}
                     {:outcome outcome :uploads (filterv #(= "upload" (second %)) @calls)})))

(defflow different-content-replaces-the-remote-file-flow
  {:init #(local-invoice! "abcd")}
  (flow/flow "override true replaces different content and verifies the new size"
             [local-path (flow/get-state :local-path)
              drive (flow/invoke #(fake-drive/drive-with
                                   {"/my-files/Invoices" {:type :folder}
                                    "/my-files/Invoices/2026" {:type :folder}
                                    "/my-files/Invoices/2026/invoice.pdf" {:type :file :content "abc"}}))
              calls (flow/invoke #(atom []))
              outcome (flow/invoke #(drive/upload-file! (cli-handler drive calls true) local-path "2026/invoice.pdf"))]
             (match? {:outcome {:action :store :stored {:verified true :size 4}}
                      :content "abcd"
                      :strategy "replace"}
                     {:outcome outcome
                      :content (:content (get @drive "/my-files/Invoices/2026/invoice.pdf"))
                      :strategy (some #(when (= "upload" (second %)) (second (drop-while (complement #{"-f"}) %)))
                                      @calls)})))

(defflow skipped-upload-is-not-reported-as-stored-flow
  {:init #(local-invoice! "abcd")}
  (flow/flow "a file that appeared before the upload is refused instead of verified"
             [local-path (flow/get-state :local-path)
              drive (flow/invoke #(fake-drive/drive-with {"/my-files/Invoices" {:type :folder}}))
              calls (flow/invoke #(atom []))
              effects (flow/return (drive-cli/drive-cli-effects!
                                    (assoc cli-settings :override false)
                                    (fn [{:keys [arguments] :as request}]
                                      (when (= "upload" (second arguments))
                                        (swap! drive assoc "/my-files/Invoices/invoice.pdf"
                                               {:type :file :content "zz"}))
                                      ((fake-drive/fake-drive-runner! drive calls) request))))
              refusal (flow/invoke #(try ((:store! effects) local-path "Invoices/invoice.pdf")
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
             (match? {:reason :upload-unverified :remote-path "Invoices/invoice.pdf"} refusal)))

(defn- store-refusal!
  "Store a local file through a runner that meddles with the fake Drive around each upload."
  [local-path meddle!]
  (let [drive (fake-drive/drive-with {"/my-files/Invoices" {:type :folder}})
        runner (fake-drive/fake-drive-runner! drive (atom []))
        effects (drive-cli/drive-cli-effects!
                 (assoc cli-settings :override false)
                 (fn [{:keys [arguments] :as request}]
                   (if (= "upload" (second arguments))
                     (meddle! drive #(runner request))
                     (runner request))))]
    (try ((:store! effects) local-path "Invoices/invoice.pdf")
         (catch clojure.lang.ExceptionInfo e (ex-data e)))))

(defflow an-upload-needs-both-a-transfer-and-the-right-size-flow
  {:init #(local-invoice! "abcd")}
  (flow/flow "neither a skipped file of the same size nor a truncated transfer is reported as stored"
             [local-path (flow/get-state :local-path)
              put! (flow/return (fn [drive content]
                                  (swap! drive assoc "/my-files/Invoices/invoice.pdf" {:type :file :content content})))
              skipped (flow/invoke #(store-refusal! local-path (fn [drive upload!]
                                                                 (put! drive "zzzz")
                                                                 (upload!))))
              truncated (flow/invoke #(store-refusal! local-path (fn [drive upload!]
                                                                   (let [answer (upload!)]
                                                                     (put! drive "ab")
                                                                     answer))))]
             (match? {:skipped {:reason :upload-unverified} :truncated {:reason :upload-unverified}}
                     {:skipped skipped :truncated truncated})))

(defflow only-a-missing-or-signed-out-cli-is-unavailable-flow
  (flow/flow "exit 127 means the CLI is missing; any other failure is reported as a failed command"
             [refusal-for (flow/return
                           (fn [outcome]
                             (try ((:remote-metadata! (drive-cli/drive-cli-effects! cli-settings (constantly outcome)))
                                   "Invoices/invoice.pdf")
                                  (catch clojure.lang.ExceptionInfo e (ex-data e)))))
              missing (flow/invoke #(refusal-for {:exit 127 :out "" :err "not found"}))
              failed (flow/invoke #(refusal-for {:exit 2 :out "" :err "network unreachable"}))]
             (match? {:missing {:reason :drive-cli-unavailable :exit 127}
                      :failed {:reason :drive-cli-failed :exit 2}}
                     {:missing missing :failed failed})))

(defflow signed-out-cli-is-reported-unavailable-flow
  (flow/flow "a Drive CLI without a session is refused as unavailable"
             [drive (flow/invoke #(fake-drive/drive-with {}))
              effects (flow/return (drive-cli/drive-cli-effects!
                                    (assoc cli-settings :credentials-store "keychain")
                                    (fake-drive/fake-drive-runner! drive (atom []))))
              refusal (flow/invoke #(try ((:remote-metadata! effects) "Invoices/invoice.pdf")
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
             (match? {:reason :drive-cli-unavailable :exit 1} refusal)))

(defflow listing-and-download-round-trip-flow
  {:init #(local-invoice! "unused")}
  (flow/flow "a listed remote file downloads to the requested local path with its fingerprint"
             [workspace (flow/get-state :workspace)
              drive (flow/invoke #(fake-drive/drive-with
                                   {"/my-files/Invoices" {:type :folder}
                                    "/my-files/Invoices/invoice.pdf" {:type :file :content "abc"}}))
              handler (flow/return (cli-handler drive (atom []) false))
              files (flow/invoke #(drive/list-files! handler ""))
              downloaded (flow/invoke #(drive/download-file! handler "invoice.pdf" (str workspace "/copy.pdf")))]
             (match? {:files [{:name "invoice.pdf" :type :file :size 3}]
                      :downloaded {:local-path (str workspace "/copy.pdf")
                                   :sha256 "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"}}
                     {:files files :downloaded downloaded})))

(defn- cluttering-runner
  "Wrap a fake Drive CLI so an upload leaves a locked entry in its transfer workspace."
  [drive locked]
  (let [runner (fake-drive/fake-drive-runner! drive (atom []))]
    (fn [{:keys [arguments] :as request}]
      (let [outcome (runner request)]
        (when (= "upload" (second arguments))
          (let [staged (some #(let [file (java.io.File. ^String %)] (when (.isFile file) file)) arguments)
                folder (java.io.File. (.getParentFile ^java.io.File staged) "stuck")]
            (.mkdir folder)
            (spit (java.io.File. folder "partial") "x")
            (.setWritable folder false false)
            (reset! locked folder)))
        outcome))))

(defflow a-workspace-that-cannot-be-removed-is-reported-flow
  {:init #(local-invoice! "abc")}
  (flow/flow "a leftover plaintext copy is refused loudly, naming the folder that holds it"
             [local-path (flow/get-state :local-path)
              workspace (flow/get-state :workspace)
              staging-dir (flow/return (str workspace "/leftover/staging"))
              locked (flow/invoke #(atom nil))
              effects (flow/invoke #(drive-cli/drive-cli-effects!
                                     (assoc cli-settings :override false :staging-dir staging-dir)
                                     (cluttering-runner (fake-drive/drive-with
                                                         {"/my-files/Invoices" {:type :folder}})
                                                        locked)))
              refusal (flow/invoke #(try ((:store! effects) local-path "Invoices/invoice.pdf")
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))
              reported (flow/invoke #(directories? (:workspaces refusal)))
              _ (flow/invoke #(.setWritable ^java.io.File @locked true true))]
             (match? {:reason :workspace-not-removed} refusal)
             (match? [true] reported)))

(defn- refusal-while-deletes-fail!
  "Run an effect while `fails?` breaks file deletion; return the refusal's data."
  [effect! fails?]
  (let [delete-file io/delete-file]
    (with-redefs [io/delete-file (fn [file & more]
                                   (if (fails?)
                                     (throw (java.io.IOException. "synthetic delete failure"))
                                     (apply delete-file file more)))]
      (try (effect!)
           (catch clojure.lang.ExceptionInfo e (ex-data e))))))

(defflow a-cleanup-refusal-names-a-folder-that-still-exists-flow
  {:init #(local-invoice! "abc")}
  (flow/flow "a delete that fails once is reported without a retry that empties the report"
             [local-path (flow/get-state :local-path)
              workspace (flow/get-state :workspace)
              staging-dir (flow/return (str workspace "/transient/staging"))
              effects (flow/invoke #(drive-cli/drive-cli-effects!
                                     (assoc cli-settings :override false :staging-dir staging-dir)
                                     (fake-drive/fake-drive-runner!
                                      (fake-drive/drive-with {"/my-files/Invoices" {:type :folder}})
                                      (atom []))))
              refusal (flow/invoke #(let [calls (atom 0)]
                                      (refusal-while-deletes-fail!
                                       (fn [] ((:store! effects) local-path "Invoices/invoice.pdf"))
                                       (fn [] (= 1 (swap! calls inc))))))
              reported (flow/invoke #(directories? (:workspaces refusal)))]
             (match? {:reason :workspace-not-removed} refusal)
             (match? [true] reported)))

(defflow every-leftover-workspace-is-reported-flow
  {:init #(local-invoice! "abc")}
  (flow/flow "a checksum download that cannot clean up names its inner and outer folders"
             [workspace (flow/get-state :workspace)
              staging-dir (flow/return (str workspace "/nested/staging"))
              effects (flow/invoke #(drive-cli/drive-cli-effects!
                                     (assoc cli-settings :override true :staging-dir staging-dir)
                                     (fake-drive/fake-drive-runner!
                                      (fake-drive/drive-with
                                       {"/my-files/Invoices" {:type :folder}
                                        "/my-files/Invoices/invoice.pdf" {:type :file :content "old"}})
                                      (atom []))))
              refusal (flow/invoke #(refusal-while-deletes-fail!
                                     (fn [] ((:remote-metadata! effects) "Invoices/invoice.pdf"))
                                     (constantly true)))
              reported (flow/invoke #(directories? (:workspaces refusal)))]
             (match? {:reason :workspace-not-removed} refusal)
             (match? [true true] reported)))
