(ns proton-drive.leftovers-flow-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [proton-drive.fake-drive :as fake-drive]
            [proton-drive.plugin.cli :as cli]
            [proton-drive.plugin.handler :as drive]
            [proton-drive.plugin.leftovers :as leftovers]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files LinkOption]
           [java.nio.file.attribute FileAttribute PosixFilePermissions]))

(defn- workspace!
  "A temporary folder holding one local invoice and the settings of an upload."
  []
  (let [workspace (str (Files/createTempDirectory "proton-drive-leftovers" (make-array FileAttribute 0)))
        local-path (str workspace "/invoice.pdf")]
    (spit local-path "abc")
    {:workspace workspace
     :local-path local-path
     :settings {:root "Invoices" :runtime-dir (str workspace "/runtime")
                :cleanup-retry {:command "hermes" :deliver "inbox" :after-minutes 60}}}))

(defn- delete-workspace!
  "Delete the temporary folder and everything in it."
  [{:keys [workspace]}]
  (doseq [entry (reverse (file-seq (io/file workspace)))]
    (io/delete-file entry true)))

(defn- upload-with-a-stuck-copy!
  "Upload while the snapshot can't be deleted; the outcome or what was thrown, and the jobs."
  [{:keys [settings local-path]} {:keys [drive schedule!]}]
  (let [jobs (atom [])
        delete-file io/delete-file
        run! (fn [{:keys [arguments]}] (swap! jobs conj arguments) (schedule! arguments))
        result (with-redefs [io/delete-file (fn [file & [silently]]
                                              (if (re-find #"/snapshot\d+" (str file))
                                                (or silently (throw (java.io.IOException. "synthetic")))
                                                (delete-file file silently)))]
                 (try {:outcome (cli/main! {:command :upload :settings settings :local-path local-path
                                            :remote-path "invoice.pdf"
                                            :run-command! (fake-drive/fake-drive-runner! drive (atom []))
                                            :schedule-command! run!})}
                      (catch Throwable thrown {:outcome (ex-data thrown) :thrown thrown})))]
    (assoc result :jobs @jobs)))

(defn- empty-drive
  "A fake Drive with an empty Invoices folder."
  []
  (fake-drive/drive-with {"/my-files/Invoices" {:type :folder}}))

(defn- folder?
  "True for the path of an upload's snapshot folder that is still on disk."
  [path]
  (boolean (and path (re-find #"/staging/snapshot\d+$" path) (.isDirectory (io/file path)))))

(defn- noted-folders-exist
  "For each suppressed note of an error, whether the folder it names is still on disk."
  [^Throwable error]
  (mapv (comp folder? :path :leftover ex-data) (.getSuppressed error)))

(defn- retry?
  "True for the arguments of the clean-up retry, false for the notice."
  [arguments]
  (some? (some #{"--workdir"} arguments)))

(def ^:private scheduled (constantly {:exit 0 :out "Created job: 000000000000" :err ""}))

(defn- clean-up!
  "Run the clean-up command on one folder; its outcome or refusal."
  [path]
  (try (cli/main! {:command :clean-up :settings {} :leftover-path (str path)})
       (catch clojure.lang.ExceptionInfo refusal (ex-data refusal))))

(defflow a-copy-that-stays-behind-is-announced-and-retried-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "the upload still counts, and one notice and one retry are scheduled for the folder left behind"
             [state (flow/get-state identity)
              {:keys [outcome jobs]} (flow/invoke #(upload-with-a-stuck-copy! state {:drive (empty-drive)
                                                                                     :schedule! scheduled}))
              path (flow/return (get-in outcome [:leftover :path]))]
             (match? {:outcome {:action :store :stored {:verified true}
                                :leftover {:path string? :retry-at string? :scheduled true :announced true}}
                      :still-there? true :absolute? true :jobs-naming-the-folder 2}
                     {:outcome outcome
                      :still-there? (.isDirectory (io/file path))
                      :absolute? (.isAbsolute (io/file path))
                      :jobs-naming-the-folder (count (filter #(str/includes? (nth % 3) path) jobs))})))

(defflow a-failed-upload-names-its-leftover-too-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "the upload's own refusal is kept and names the folder, with and without retry settings"
             [state (flow/get-state identity)
              {:keys [outcome jobs]} (flow/invoke #(upload-with-a-stuck-copy!
                                                    state {:drive (fake-drive/drive-with
                                                                   {"/my-files/Invoices" {:type :file :content "x"}})
                                                           :schedule! scheduled}))
              unscheduled (flow/invoke #(upload-with-a-stuck-copy!
                                         (update state :settings dissoc :cleanup-retry)
                                         {:drive (fake-drive/drive-with
                                                  {"/my-files/Invoices" {:type :file :content "x"}})
                                          :schedule! scheduled}))]
             (match? {:outcome {:reason :folder-conflict :leftover {:path string? :scheduled true}} :jobs 2
                      :unscheduled {:reason :folder-conflict :leftover {:path string?}}}
                     {:outcome outcome :jobs (count jobs) :unscheduled (:outcome unscheduled)})))

(defflow a-copy-that-could-not-be-made-names-its-leftover-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "a local file that can't be read is refused, naming the empty snapshot folder left behind"
             [state (flow/get-state identity)
              {:keys [outcome]} (flow/invoke #(upload-with-a-stuck-copy!
                                               (update state :local-path str ".missing")
                                               {:drive (empty-drive) :schedule! scheduled}))]
             (match? {:leftover {:path string? :scheduled true}} outcome)))

(defflow a-folder-path-with-a-line-break-never-enters-a-job-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "the copy is only reported when its path could read like an instruction"
             [state (flow/get-state identity)
              {:keys [outcome jobs]} (flow/invoke #(upload-with-a-stuck-copy!
                                                    (update-in state [:settings :runtime-dir] str "\nmore")
                                                    {:drive (empty-drive) :schedule! scheduled}))]
             (match? {:action :store :leftover {:path #"\nmore/staging/snapshot" :scheduled false :announced false}
                      :jobs []}
                     (assoc outcome :jobs jobs))))

(defn- failure-with-a-stuck-copy!
  "The message and data of an upload whose storage effect throws while its copy can't be deleted."
  [{:keys [settings local-path]} failure]
  (let [handler (drive/handler settings {:remote-metadata! (constantly {:exists? false})
                                         :store! (fn [_ _] (throw failure))})]
    (with-redefs [io/delete-file (fn [_file & [silently]] silently)]
      (try (drive/upload-file! handler local-path "invoice.pdf")
           (catch clojure.lang.ExceptionInfo refusal
             {:message (ex-message refusal) :data (ex-data refusal) :cause? (= failure (ex-cause refusal))})))))

(defflow a-failed-upload-keeps-its-own-message-and-cause-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "naming the leftover adds to a failure and never hides what went wrong"
             [state (flow/get-state identity)
              told (flow/invoke #(failure-with-a-stuck-copy! state (java.io.IOException. "disk full")))
              silent (flow/invoke #(failure-with-a-stuck-copy! state (java.io.IOException.)))
              detailed (flow/invoke #(failure-with-a-stuck-copy!
                                      state (ex-info "refused" {:reason :synthetic :size 3})))]
             (match? {:told {:message "disk full" :data {:leftover {:path string?}} :cause? true}
                      :silent {:message "The upload failed" :data {:leftover {:path string?}} :cause? true}
                      :detailed {:message "refused" :cause? true
                                 :data {:reason :synthetic :size 3 :leftover {:path string?}}}}
                     {:told told :silent silent :detailed detailed})))

(defflow an-error-stays-itself-and-names-the-leftover-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "a JVM error is rethrown as it was, carrying the folder left behind as a suppressed note"
             [state (flow/get-state identity)
              failure (flow/return (AssertionError. "synthetic"))
              caught (flow/invoke #(try (failure-with-a-stuck-copy! state failure)
                                        (catch AssertionError error error)))]
             (match? {:same? true :leftovers-exist [true]}
                     {:same? (identical? failure caught) :leftovers-exist (noted-folders-exist caught)})))

(defn- failed-fallback!
  "What an upload throws when the CLI is missing and reading the local file then fails too."
  [{:keys [local-path] :as state} failure]
  (let [input-stream io/input-stream]
    (with-redefs [io/input-stream (fn [source & options]
                                    (if (= local-path (str source))
                                      (throw failure)
                                      (apply input-stream source options)))
                  fake-drive/fake-drive-runner! (fn [& _] (constantly {:exit 127 :out "" :err ""}))]
      (:thrown (upload-with-a-stuck-copy! state {:drive (empty-drive) :schedule! scheduled})))))

(defflow a-fallback-that-fails-too-keeps-the-leftover-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "a browser plan that can't be made keeps its own failure and names the first attempt's copy"
             [state (flow/get-state identity)
              failure (flow/return (java.io.IOException. "unreadable"))
              error (flow/return (AssertionError. "synthetic"))
              refused (flow/invoke #(failed-fallback! state failure))
              broken (flow/invoke #(failed-fallback! state error))]
             (match? {:refused {:message "unreadable" :cause? true :leftover-exists? true}
                      :broken {:same? true :leftovers-exist [true]}}
                     {:refused {:message (ex-message refused) :cause? (identical? failure (ex-cause refused))
                                :leftover-exists? (folder? (get-in (ex-data refused) [:leftover :path]))}
                      :broken {:same? (identical? error broken)
                               :leftovers-exist (noted-folders-exist broken)}})))

(defflow a-runtime-folder-behind-a-link-is-used-where-it-leads-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "parent steps after a symbolic link go to the link's target, as they do for every other program"
             [{:keys [workspace] :as state} (flow/get-state identity)
              {:keys [outcome]} (flow/invoke
                                 #(let [target (doto (io/file workspace "physical" "child") .mkdirs)
                                        logical (doto (io/file workspace "logical") .mkdirs)]
                                    (Files/createSymbolicLink (.toPath (io/file logical "link")) (.toPath target)
                                                              (make-array FileAttribute 0))
                                    (upload-with-a-stuck-copy!
                                     (assoc-in state [:settings :runtime-dir] (str logical "/link/../runtime"))
                                     {:drive (empty-drive) :schedule! scheduled})))]
             (match? {:parent (str workspace "/physical/runtime/staging")}
                     {:parent (.getParent (io/file (get-in outcome [:leftover :path])))})))

(defflow a-runtime-folder-written-with-dots-still-gets-its-clean-up-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "the reported path is one the clean-up command accepts"
             [{:keys [workspace] :as state} (flow/get-state identity)
              _ (flow/invoke #(.mkdirs (io/file workspace "more")))
              {:keys [outcome]} (flow/invoke #(upload-with-a-stuck-copy!
                                               (assoc-in state [:settings :runtime-dir]
                                                         (str workspace "/./more/../dots"))
                                               {:drive (empty-drive) :schedule! scheduled}))
              cleaned (flow/invoke #(clean-up! (get-in outcome [:leftover :path])))]
             (match? {:action :removed} cleaned)))

(defflow a-fallback-to-the-browser-keeps-the-leftover-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "the browser plan of an upload without a working CLI still names the copy left behind"
             [state (flow/get-state identity)
              {:keys [outcome]} (flow/invoke #(with-redefs [fake-drive/fake-drive-runner!
                                                            (fn [& _] (constantly {:exit 127 :out "" :err ""}))]
                                                (upload-with-a-stuck-copy! state {:drive (empty-drive)
                                                                                  :schedule! scheduled})))]
             (match? {:action :browser-required :fallback {:from :drive-cli} :leftover {:path string? :scheduled true}}
                     outcome)))

(defflow a-staging-folder-that-is-a-link-still-gets-its-clean-up-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "the copy is reported below the staging link, where the clean-up command looks for it"
             [{:keys [workspace] :as state} (flow/get-state identity)
              {:keys [outcome]} (flow/invoke
                                 #(let [store (doto (io/file workspace "private-store") .mkdirs)
                                        runtime (doto (io/file workspace "runtime") .mkdirs)]
                                    (Files/createSymbolicLink (.toPath (io/file runtime "staging")) (.toPath store)
                                                              (make-array FileAttribute 0))
                                    (upload-with-a-stuck-copy! state {:drive (empty-drive) :schedule! scheduled})))
              cleaned (flow/invoke #(clean-up! (get-in outcome [:leftover :path])))]
             (match? {:cleaned {:action :removed} :left []}
                     {:cleaned cleaned :left (vec (.list (io/file workspace "private-store")))})))

(defflow a-retry-setting-that-is-not-a-map-is-refused-by-name-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "a wrong :cleanup-retry stops the upload before anything is copied; false switches it off"
             [state (flow/get-state identity)
              upload! (flow/return (fn [setting]
                                     (:outcome (upload-with-a-stuck-copy!
                                                (assoc-in state [:settings :cleanup-retry] setting)
                                                {:drive (empty-drive) :schedule! scheduled}))))
              wrong (flow/invoke #(upload! true))
              off (flow/invoke #(upload! false))]
             (match? {:wrong {:reason :invalid-cleanup-retry} :off {:action :store} :off-schedules? false}
                     {:wrong wrong :off off :off-schedules? (contains? (:leftover off) :scheduled)})))

(defflow a-refused-schedule-is-reported-with-the-upload-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "a scheduler that fails, can't start or breaks never turns a stored file into a failure"
             [state (flow/get-state identity)
              refused (flow/invoke #(upload-with-a-stuck-copy!
                                     state {:drive (empty-drive) :schedule! (constantly {:exit 1 :out "" :err ""})}))
              broken (flow/invoke #(upload-with-a-stuck-copy!
                                    state {:drive (empty-drive)
                                           :schedule! (fn [_] (throw (ex-info "synthetic"
                                                                              {:reason :command-timed-out})))}))
              error (flow/invoke #(upload-with-a-stuck-copy!
                                   state {:drive (empty-drive)
                                          :schedule! (fn [_] (throw (AssertionError. "synthetic")))}))
              misconfigured (flow/invoke #(upload-with-a-stuck-copy!
                                           (assoc-in state [:settings :cleanup-retry :after-minutes] "60")
                                           {:drive (empty-drive) :schedule! scheduled}))
              unscheduled (flow/return {:action :store :leftover {:path string? :scheduled false :announced false}})]
             (match? {:outcomes {:refused unscheduled :broken unscheduled :error unscheduled
                                 :misconfigured unscheduled}
                      :retry-times [nil nil nil nil]}
                     {:outcomes (update-vals {:refused refused :broken broken :error error
                                              :misconfigured misconfigured}
                                             :outcome)
                      :retry-times (mapv #(get-in % [:outcome :leftover :retry-at])
                                         [refused broken error misconfigured])})))

(defflow a-deletion-that-breaks-never-replaces-the-upload-result-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "a stored file stays stored, and a failure keeps its own reason, when deleting the copy throws"
             [state (flow/get-state identity)
              upload! (flow/return (fn [drive]
                                     (with-redefs [leftovers/remove-snapshot!
                                                   (fn [& _] (throw (AssertionError. "synthetic")))]
                                       (-> (upload-with-a-stuck-copy! state {:drive drive :schedule! scheduled})
                                           :outcome))))
              stored (flow/invoke #(upload! (empty-drive)))
              failed (flow/invoke #(upload! (fake-drive/drive-with {"/my-files/Invoices" {:type :file :content "x"}})))
              leftover (flow/return {:path #"/staging/snapshot\d+$" :scheduled false :announced false})]
             (match? {:stored {:action :store :leftover leftover} :failed {:reason :folder-conflict :leftover leftover}}
                     {:stored stored :failed failed})))

(defflow each-job-is-tried-on-its-own-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "a failed retry is announced as such, and a failed notice does not stop the retry"
             [state (flow/get-state identity)
              failing (flow/return (fn [fails?]
                                     (upload-with-a-stuck-copy!
                                      state {:drive (empty-drive)
                                             :schedule! #(if (fails? %) {:exit 1 :out "" :err ""} (scheduled))})))
              no-retry (flow/invoke #(failing retry?))
              no-notice (flow/invoke #(failing (complement retry?)))]
             (match? {:no-retry {:scheduled false :announced true} :says-so? true
                      :no-notice {:scheduled true :announced false} :jobs [2 2]}
                     {:no-retry (get-in no-retry [:outcome :leftover])
                      :says-so? (str/includes? (nth (last (:jobs no-retry)) 3) "no retry could be scheduled")
                      :no-notice (get-in no-notice [:outcome :leftover])
                      :jobs (mapv (comp count :jobs) [no-retry no-notice])})))

(defflow without-retry-settings-the-copy-is-only-reported-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "an upload that leaves a copy names its folder, and schedules nothing unless :cleanup-retry is set"
             [state (flow/get-state identity)
              {:keys [outcome jobs]} (flow/invoke #(upload-with-a-stuck-copy!
                                                    (update state :settings dissoc :cleanup-retry)
                                                    {:drive (empty-drive) :schedule! scheduled}))]
             (match? {:leftover-keys [:path] :jobs []}
                     {:leftover-keys (keys (:leftover outcome)) :jobs jobs})))

(defflow a-clean-upload-mentions-no-leftover-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "nothing is scheduled or reported when the private copy is deleted"
             [{:keys [settings local-path]} (flow/get-state identity)
              jobs (flow/invoke #(atom []))
              outcome (flow/invoke #(cli/main! {:command :upload :settings settings :local-path local-path
                                                :remote-path "invoice.pdf"
                                                :run-command! (fake-drive/fake-drive-runner! (empty-drive) (atom []))
                                                :schedule-command! (fn [job] (swap! jobs conj job) (scheduled))}))]
             (match? {:action :store :reported? false :jobs []}
                     {:action (:action outcome) :reported? (contains? outcome :leftover) :jobs @jobs})))

(defn- folder!
  "Create a folder below the workspace holding the given files."
  [workspace name & files]
  (let [folder (io/file workspace "proton-drive" "staging" name)]
    (.mkdirs folder)
    (doseq [file files] (spit (io/file folder file) "abc"))
    (Files/setPosixFilePermissions (.toPath folder) (PosixFilePermissions/fromString "rwx------"))
    folder))

(defflow the-clean-up-command-removes-one-snapshot-folder-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "a leftover snapshot goes away, even an empty one; one already gone is fine, and its neighbours stay"
             [workspace (flow/get-state :workspace)
              leftover (flow/invoke #(folder! workspace "snapshot1" "invoice.pdf"))
              neighbour (flow/invoke #(folder! workspace "snapshot2" "other.pdf"))
              empty-folder (flow/invoke #(folder! workspace "snapshot7"))
              emptied (flow/invoke #(clean-up! empty-folder))
              removed (flow/invoke #(clean-up! leftover))
              again (flow/invoke #(clean-up! leftover))]
             (match? {:emptied {:action :removed} :removed {:action :removed} :again {:action :already-gone}
                      :left [] :neighbour ["other.pdf"]}
                     {:emptied emptied :removed removed :again again
                      :left (filterv #(.exists %) [empty-folder leftover])
                      :neighbour (vec (.list neighbour))})))

(defflow the-clean-up-command-refuses-any-other-folder-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "another folder, a link, a shared folder, or one with more than its one file is refused and left alone"
             [workspace (flow/get-state :workspace)
              transfer (flow/invoke #(folder! workspace "transfer1" "invoice.pdf"))
              crowded (flow/invoke #(folder! workspace "snapshot3" "a.pdf" "b.pdf"))
              nested (flow/invoke #(doto (folder! workspace "snapshot4") (-> (io/file "inner") .mkdir)))
              linked (flow/invoke #(let [link (io/file workspace "proton-drive" "staging" "snapshot5")]
                                     (Files/createSymbolicLink (.toPath link) (.toPath transfer)
                                                               (make-array FileAttribute 0))
                                     link))
              shared (flow/invoke #(let [folder (folder! workspace "snapshot8" "shared.pdf")]
                                     (Files/setPosixFilePermissions (.toPath folder)
                                                                    (PosixFilePermissions/fromString "rwxr-x---"))
                                     folder))
              refusals (flow/invoke #(mapv (comp :reason clean-up!) [transfer crowded nested linked shared]))]
             (match? {:refusals [:not-a-snapshot :not-a-snapshot :not-a-snapshot :not-a-snapshot :not-a-snapshot]
                      :left [["invoice.pdf"] 2 ["inner"] ["shared.pdf"]] :link? true}
                     {:refusals refusals
                      :left [(vec (.list transfer)) (count (.list crowded)) (vec (.list nested)) (vec (.list shared))]
                      :link? (Files/exists (.toPath linked) (into-array [LinkOption/NOFOLLOW_LINKS]))})))

(defflow a-copy-that-still-cannot-be-deleted-is-refused-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "the clean-up command never claims success while the folder is still there"
             [workspace (flow/get-state :workspace)
              stuck (flow/invoke #(folder! workspace "snapshot6" "invoice.pdf"))
              refusal (flow/invoke #(with-redefs [io/delete-file (fn [_file & [silently]] silently)]
                                      (clean-up! stuck)))]
             (match? {:reason :leftover-not-removed :path (str stuck)} refusal)))
