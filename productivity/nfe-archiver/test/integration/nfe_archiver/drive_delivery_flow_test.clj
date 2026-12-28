(ns nfe-archiver.drive-delivery-flow-test
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [nfe-archiver.plugin.cli :as cli]
            [nfe-archiver.plugin.state-store :as store]
            [nfe-archiver.workspace :as workspace])
  (:import [java.nio.file Files]
           [java.time Duration Instant]
           [java.util Arrays]))

(def ^:private fiscal-id "00000000000000000000000000000000000000000000")

(def ^:private remote-path "2026/shopping/00000000000-ExampleGadget-nfe.pdf")

(def ^:private drive-path (str "/my-files/" remote-path))

(def ^:private content
  "Bytes a text round trip would corrupt."
  (byte-array [37 80 68 70 45 -30 -29 -49 -45 0 10]))

(defn- read-bytes [path]
  (Files/readAllBytes (.toPath (io/file path))))

(defn- node [drive path]
  (let [bytes (get @drive path)
        node-name (last (str/split path #"/"))]
    (cond-> {"name" {"value" node-name} "type" (if (= :folder bytes) "folder" "file")}
      (not= :folder bytes) (assoc "activeRevision" {"claimedSize" (alength ^bytes bytes)}))))

(defn- ok [value]
  {:exit 0 :out (json/write-str value) :err ""})

(defn- fake-drive-runner
  "An in-memory Proton Drive CLI; `stored` alters the bytes an upload keeps."
  [drive calls stored]
  (fn [{[_ action & options] :arguments}]
    (swap! calls conj action)
    (let [paths (remove #(or (str/starts-with? % "-") (#{"merge" "skip" "replace" "remove"} %)) options)]
      (case action
        "info" (if (contains? @drive (last paths))
                 (ok (node drive (last paths)))
                 {:exit 1 :out "" :err "Node not found: x\n"})
        "create-folder" (let [[parent folder] paths]
                          (swap! drive assoc (str parent "/" folder) :folder)
                          (ok {}))
        "upload" (let [[local parent] paths
                       target (str parent "/" (.getName (io/file local)))]
                   (if (contains? @drive target)
                     (ok {"transferredItems" 0 "failedItems" 0})
                     (do (swap! drive assoc target (stored (read-bytes local)))
                         (ok {"transferredItems" 1 "failedItems" 0}))))
        "download" (let [[remote folder] paths]
                     (io/copy (get @drive remote) (io/file folder (last (str/split remote #"/"))))
                     (ok {"transferredItems" 1 "failedItems" 0}))))))

(defn- pending-invoice! []
  (let [directory (workspace/workspace! "nfe-drive")
        local-path (str directory "/invoice.pdf")
        settings {:destination {:type :proton-drive}
                  :runtime-dir directory
                  :state-file (str directory "/archive.edn")
                  :tempfile (str directory "/archive.edn.tmp")
                  :plan-file (str directory "/pending.edn")}]
    (io/copy content (io/file local-path))
    (store/save-state! (:state-file settings) (:tempfile settings)
                       {:pending {fiscal-id {:fiscal-id fiscal-id
                                             :local-path local-path
                                             :remote-path remote-path
                                             :override false
                                             :sha256 (store/file-sha256! local-path)}}
                        :archived {}})
    {:settings settings :local-path local-path}))

(defn- deliver-with!
  [settings effects]
  (let [output (java.io.StringWriter.)
        summary (binding [*out* output]
                  (cli/main! (merge {:command :deliver
                                     :settings settings
                                     :verified-at "2026-12-14T18:00:00-03:00"}
                                    effects)))]
    {:summary summary
     :output (str output)
     :state (store/read-state! (:state-file settings))}))

(defn- deliver!
  [settings runner]
  (deliver-with! settings {:run-command! runner}))

(deftest drive-cli-uploads-verifies-the-checksum-and-archives
  (let [{:keys [settings local-path]} (pending-invoice!)
        drive (atom {"/my-files" :folder})
        calls (atom [])
        {:keys [summary output state]} (deliver! settings (fake-drive-runner drive calls identity))]
    (is (= {:delivered 1 :browser-required 0 :pending 0 :archived 1} summary))
    (is (Arrays/equals ^bytes content ^bytes (get @drive drive-path)))
    (is (= "download" (last (remove #{"info"} @calls)))
        "the remote copy is fingerprinted before acknowledging")
    (is (contains? (:archived state) fiscal-id))
    (is (not (.exists (io/file local-path))))
    (is (not (re-find #"ExampleGadget|00000000000|my-files" output))
        "the command prints only counts, never a destination path")))

(defn- job-recorder!
  "A stand-in for the Hermes command that logs each call's arguments, then exits."
  [directory exit-code]
  (let [script (io/file directory "hermes")]
    (spit script (str "#!/bin/sh\n{ printf '%s\\000' \"$@\"; printf '\\036'; } >> \"$0.log\"\nexit " exit-code "\n"))
    (.setExecutable script true)
    {:command (str script) :log (str script ".log")}))

(defn- recorded-jobs
  "The argument lists a job recorder logged."
  [log]
  (when (.exists (io/file log))
    (mapv #(str/split % #"\u0000") (str/split (slurp log) #"\u001e"))))

(defn- option
  "The value after one flag of a job's arguments."
  [arguments flag]
  (second (drop-while #(not= flag %) arguments)))

(defn- deliver-with-a-stuck-copy!
  "Deliver while the upload's private copy can't be deleted."
  [settings runner]
  (let [delete-file io/delete-file]
    (with-redefs [io/delete-file (fn [file & [silently]]
                                   (if (re-find #"/snapshot\d+" (str file))
                                     silently
                                     (delete-file file silently)))]
      (deliver! settings runner))))

(defn- leftover-errors
  "The reasons of a summary's cleanup errors, and whether each named folder is on disk."
  [summary]
  (mapv (fn [{:keys [reason workspaces]}]
          [reason (mapv #(and (re-find #"/staging/snapshot\d+$" %) (.isDirectory (io/file %))) workspaces)])
        (:cleanup-errors summary)))

(deftest a-copy-left-behind-without-a-retry-is-counted-and-named-only-to-callers
  (let [counts {:delivered 1 :browser-required 0 :pending 0 :archived 1 :cleanup-failed 1}]
    (doseq [retry [nil (fn [directory] {:command (:command (job-recorder! directory 1)) :deliver "inbox"})]]
      (let [{:keys [settings]} (pending-invoice!)
            {:keys [summary output]} (deliver-with-a-stuck-copy!
                                      (cond-> settings
                                        retry (assoc-in [:destination :cleanup-retry] (retry (:runtime-dir settings))))
                                      (fake-drive-runner (atom {"/my-files" :folder}) (atom []) identity))]
        (is (= counts (dissoc summary :cleanup-errors)))
        (is (= [[:copy-left-behind [true]]] (leftover-errors summary)))
        (is (str/includes? output ":cleanup-failed 1"))
        (is (not (str/includes? output "snapshot")) "the command never prints a path")))))

(deftest a-failed-upload-reports-its-copy-beside-its-own-reason
  (let [{:keys [settings]} (pending-invoice!)
        {:keys [summary]} (deliver-with-a-stuck-copy!
                           settings (constantly {:exit 2 :out "" :err "network unreachable"}))]
    (is (= {:delivered 0 :browser-required 0 :pending 1 :archived 0 :needs-review 1 :cleanup-failed 1}
           (dissoc summary :cleanup-errors)))
    (is (= [[:copy-left-behind [true]]] (leftover-errors summary)))))

(deftest a-copy-left-behind-is-reported-whatever-fails-after-the-upload
  (let [stuck-delivery! (fn [drive stored meddle!]
                          (let [{:keys [settings local-path]} (pending-invoice!)
                                runner (fake-drive-runner (atom drive) (atom []) stored)]
                            (:summary (deliver-with-a-stuck-copy!
                                       settings
                                       (fn [{[_ action] :arguments :as request}]
                                         (or (when (= "download" action) (meddle! local-path))
                                             (runner request)))))))
        empty-drive {"/my-files" :folder}]
    (testing "the stored copy differs, so nothing is acknowledged"
      (let [summary (stuck-delivery! empty-drive (fn [bytes] (byte-array (reverse bytes))) (constantly nil))]
        (is (= [1 0 1] ((juxt :needs-review :delivered :cleanup-failed) summary)))
        (is (= [[:copy-left-behind [true]]] (leftover-errors summary)))))
    (testing "the checksum of a file that is already there can't be read"
      (let [summary (stuck-delivery! (assoc empty-drive drive-path (.getBytes "another invoice" "UTF-8")) identity
                                     (constantly {:exit 2 :out "" :err "network unreachable"}))]
        (is (= [1 0 1] ((juxt :needs-review :delivered :cleanup-failed) summary)))
        (is (= [[:copy-left-behind [true]]] (leftover-errors summary)))))
    (testing "the archived invoice's local file can't be deleted either"
      (let [{:keys [settings local-path]} (pending-invoice!)
            save! store/save-state!
            {:keys [summary]} (with-redefs [store/save-state! (fn [path tempfile state]
                                                                (save! path tempfile state)
                                                                (spit local-path "edited by hand"))]
                                (deliver-with-a-stuck-copy!
                                 settings (fake-drive-runner (atom empty-drive) (atom []) identity)))]
        (is (= [nil 1 1] ((juxt :needs-review :delivered :cleanup-failed) summary)))
        (is (= [[:changed-local-pdf [true]]] (leftover-errors summary)))
        (is (every? :local-path (:cleanup-errors summary)))))))

(deftest a-temporary-copy-left-behind-is-retried-through-the-destination-settings
  (let [{:keys [settings]} (pending-invoice!)
        {:keys [command log]} (job-recorder! (:runtime-dir settings) 0)
        before (Instant/now)
        {:keys [summary]} (deliver-with-a-stuck-copy!
                           (assoc-in settings [:destination :cleanup-retry] {:command command :deliver "inbox"})
                           (fake-drive-runner (atom {"/my-files" :folder}) (atom []) identity))
        [retry notice :as jobs] (recorded-jobs log)
        minutes-until (fn [[_ _ instant]] (.toMinutes (Duration/between before (Instant/parse instant))))]
    (is (= {:delivered 1 :browser-required 0 :pending 0 :archived 1} summary))
    (is (= [["cron" "create"] ["cron" "create"]] (map #(take 2 %) jobs)))
    (is (= ["inbox" "inbox"] (map #(option % "--deliver") jobs)))
    (is (<= 59 (minutes-until retry) 60))
    (is (<= 0 (minutes-until notice) 1))
    (is (re-find #"/proton-drive-handler$" (option retry "--workdir"))
        "the retry runs in the Drive skill's folder, not in the archiver's")))

(deftest a-stored-copy-that-differs-is-never-acknowledged
  (let [{:keys [settings local-path]} (pending-invoice!)
        drive (atom {"/my-files" :folder})
        same-size-other-bytes (fn [bytes] (byte-array (reverse bytes)))
        {:keys [summary state]} (deliver! settings (fake-drive-runner drive (atom []) same-size-other-bytes))]
    (is (= {:delivered 0 :browser-required 0 :pending 1 :archived 0 :needs-review 1} summary))
    (is (contains? (:pending state) fiscal-id))
    (is (.exists (io/file local-path)))))

(deftest an-existing-remote-file-is-archived-only-when-its-checksum-matches
  (testing "identical content, for example from an interrupted earlier run"
    (let [{:keys [settings]} (pending-invoice!)
          drive (atom {"/my-files" :folder drive-path content})
          calls (atom [])
          {:keys [summary]} (deliver! settings (fake-drive-runner drive calls identity))]
      (is (= {:delivered 1 :browser-required 0 :pending 0 :archived 1} summary))
      (is (not-any? #{"upload"} @calls))))
  (testing "different content stays untouched and pending"
    (let [{:keys [settings local-path]} (pending-invoice!)
          other (.getBytes "another invoice" "UTF-8")
          drive (atom {"/my-files" :folder drive-path other})
          {:keys [summary]} (deliver! settings (fake-drive-runner drive (atom []) identity))]
      (is (= {:delivered 0 :browser-required 0 :pending 1 :archived 0 :ignored 1} summary))
      (is (identical? other (get @drive drive-path)))
      (is (.exists (io/file local-path))))))

(deftest a-signed-out-cli-falls-back-to-the-browser-and-says-so
  (let [{:keys [settings local-path]} (pending-invoice!)
        signed-out (fn [_request] {:exit 1 :out "" :err "You need to login first\n"})
        {:keys [summary]} (deliver! settings signed-out)]
    (is (= {:delivered 0 :browser-required 1 :pending 1 :archived 0 :drive-cli-unavailable 1} summary))
    (is (.exists (io/file local-path)))))

(deftest the-browser-provider-never-runs-the-cli
  (let [{:keys [settings]} (pending-invoice!)
        calls (atom [])
        {:keys [summary]} (deliver! (assoc-in settings [:destination :effects-provider] :browser)
                                    (fake-drive-runner (atom {}) calls identity))]
    (is (= {:delivered 0 :browser-required 1 :pending 1 :archived 0} summary))
    (is (empty? @calls))))

(deftest a-pdf-changed-during-verification-is-neither-archived-nor-deleted
  (let [{:keys [settings local-path]} (pending-invoice!)
        {:keys [summary state]} (deliver-with! settings
                                               {:upload! (fn [_document] {:status :uploaded})
                                                :verify! (fn [_evidence]
                                                           (spit local-path "rewritten while verifying")
                                                           {:verified true})})]
    (is (= {:delivered 0 :browser-required 0 :pending 1 :archived 0 :needs-review 1} summary))
    (is (contains? (:pending state) fiscal-id))
    (is (.exists (io/file local-path)))))

(deftest a-pdf-changed-after-verification-is-kept-and-reported-without-its-path
  (let [{:keys [settings local-path]} (pending-invoice!)
        {:keys [summary output]} (deliver-with! settings
                                                {:upload! (fn [_document] {:status :uploaded})
                                                 :verify! (fn [_evidence] {:verified true})
                                                 :verification-time! (fn []
                                                                       (spit local-path "rewritten late")
                                                                       "2026-12-14T18:00:00-03:00")})]
    (is (= "rewritten late" (slurp local-path)))
    (is (= 1 (:cleanup-failed summary)))
    (is (not (str/includes? output local-path))
        "cron output carries counts and reasons, never a local path")))

(deftest a-verification-copy-that-cannot-be-removed-blocks-the-acknowledgement
  (let [{:keys [settings local-path]} (pending-invoice!)
        drive (atom {"/my-files" :folder drive-path content})
        fake (fake-drive-runner drive (atom []) identity)
        verification-folders #(->> (.listFiles (io/file (:runtime-dir settings) "proton-drive"))
                                   (filter (fn [file] (str/starts-with? (.getName file) "verify"))))
        cluttering-runner (fn [{[_ action] :arguments :as request}]
                            (when (= "download" action)
                              (doseq [folder (verification-folders)]
                                (spit (io/file folder "stuck") "x")))
                            (fake request))
        {:keys [summary state]} (deliver! settings cluttering-runner)]
    (is (= {:delivered 0 :pending 1 :archived 0 :needs-review 1 :cleanup-failed 1}
           (select-keys summary [:delivered :pending :archived :needs-review :cleanup-failed])))
    (is (contains? (:pending state) fiscal-id))
    (is (.exists (io/file local-path)))))

(deftest the-queued-override-policy-wins-over-a-later-config-change
  (testing "queued as never overwrite"
    (let [{:keys [settings]} (pending-invoice!)
          other (.getBytes "another invoice" "UTF-8")
          drive (atom {"/my-files" :folder drive-path other})
          {:keys [summary]} (deliver! (assoc-in settings [:destination :override] true)
                                      (fake-drive-runner drive (atom []) identity))]
      (is (= 1 (:ignored summary)))
      (is (identical? other (get @drive drive-path))))))

(deftest a-cli-signed-out-before-the-checksum-download-reports-the-browser-fallback
  (doseq [seeded [{"/my-files" :folder drive-path content} {"/my-files" :folder}]]
    (let [{:keys [settings local-path]} (pending-invoice!)
          fake (fake-drive-runner (atom seeded) (atom []) identity)
          expiring (fn [{[_ action] :arguments :as request}]
                     (if (= "download" action)
                       {:exit 1 :out "" :err "You need to login first\n"}
                       (fake request)))
          {:keys [summary]} (deliver! settings expiring)]
      (is (= {:delivered 0 :browser-required 1 :pending 1 :archived 0 :drive-cli-unavailable 1}
             summary))
      (is (.exists (io/file local-path))))))

(deftest the-private-plan-says-which-entry-may-use-the-browser
  (let [{:keys [settings]} (pending-invoice!)
        plan-status #(mapv :delivery-status (:pending (store/read-state! (:plan-file settings))))]
    (deliver! settings (fn [_request] {:exit 1 :out "" :err "You need to login first\n"}))
    (is (= [:browser-required] (plan-status)))
    (deliver! settings (fake-drive-runner (atom {"/my-files" :folder drive-path (.getBytes "x" "UTF-8")})
                                          (atom []) identity))
    (is (= [:ignored] (plan-status)))))

(deftest a-transfer-copy-left-by-the-drive-handler-counts-as-a-cleanup-failure
  (doseq [reason [:workspace-not-removed :download-failed]]
    (let [{:keys [settings]} (pending-invoice!)
          refusal (ex-info "synthetic refusal" {:reason reason :workspaces ["/tmp/synthetic"]})
          {:keys [summary]} (deliver-with! settings {:upload! (fn [_document] (throw refusal))})]
      (is (= {:needs-review 1 :cleanup-failed 1}
             (select-keys summary [:needs-review :cleanup-failed]))
          (pr-str reason)))))

(deftest a-leftover-copy-is-returned-to-the-caller-but-never-printed
  (let [{:keys [settings]} (pending-invoice!)
        refusal (ex-info "synthetic refusal" {:reason :cleanup-failed
                                              :workspaces ["/tmp/synthetic-transfer"]
                                              :process-group 4242})
        {:keys [summary output]} (deliver-with! settings {:upload! (fn [_document] (throw refusal))})]
    (is (= [{:reason :cleanup-failed :workspaces ["/tmp/synthetic-transfer"] :process-group 4242}]
           (:cleanup-errors summary)))
    (is (not (str/includes? output "synthetic-transfer")))))

(deftest a-plan-that-cannot-be-rewritten-is-reported-with-the-delivery-counts
  (let [{:keys [settings]} (pending-invoice!)
        {:keys [summary]} (deliver! (assoc settings :plan-file (:runtime-dir settings))
                                    (fn [_request] {:exit 1 :out "" :err "You need to login first\n"}))]
    (is (= :write-failed (:plan-error summary)))
    (is (= 1 (:browser-required summary)))))
