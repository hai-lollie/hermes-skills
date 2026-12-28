(ns proton-drive.leftovers-flow-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [proton-drive.fake-drive :as fake-drive]
            [proton-drive.plugin.cli :as cli]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files LinkOption]
           [java.nio.file.attribute FileAttribute]))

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
  "Upload while the snapshot can't be deleted; the outcome or refusal, and the scheduled jobs."
  [{:keys [settings local-path]} {:keys [drive schedule!]}]
  (let [jobs (atom [])
        delete-file io/delete-file
        run! (fn [{:keys [arguments]}] (swap! jobs conj arguments) (schedule!))
        outcome (with-redefs [io/delete-file (fn [file & [silently]]
                                               (if (re-find #"/snapshot\d+" (str file))
                                                 (or silently (throw (java.io.IOException. "synthetic")))
                                                 (delete-file file silently)))]
                  (try (cli/main! {:command :upload :settings settings :local-path local-path
                                   :remote-path "invoice.pdf"
                                   :run-command! (fake-drive/fake-drive-runner! drive (atom []))
                                   :schedule-command! run!})
                       (catch clojure.lang.ExceptionInfo refusal (ex-data refusal))))]
    {:outcome outcome :jobs @jobs}))

(defn- empty-drive
  "A fake Drive with an empty Invoices folder."
  []
  (fake-drive/drive-with {"/my-files/Invoices" {:type :folder}}))

(def ^:private scheduled (constantly {:exit 0 :out "Created job: 000000000000" :err ""}))

(defflow a-copy-that-stays-behind-is-announced-and-retried-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "the upload still counts, and one notice and one retry are scheduled for the folder left behind"
             [state (flow/get-state identity)
              {:keys [outcome jobs]} (flow/invoke #(upload-with-a-stuck-copy! state {:drive (empty-drive)
                                                                                     :schedule! scheduled}))
              path (flow/return (get-in outcome [:leftover :path]))]
             (match? {:outcome {:action :store :stored {:verified true}
                                :leftover {:path string? :retry-at string? :scheduled true}}
                      :still-there? true :jobs-naming-the-folder 2}
                     {:outcome outcome :still-there? (.isDirectory (io/file path))
                      :jobs-naming-the-folder (count (filter #(str/includes? (nth % 3) path) jobs))})))

(defflow a-failed-upload-still-schedules-its-clean-up-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "the upload's own refusal is kept, and the copy left behind is still announced and retried"
             [state (flow/get-state identity)
              {:keys [outcome jobs]} (flow/invoke #(upload-with-a-stuck-copy!
                                                    state {:drive (fake-drive/drive-with
                                                                   {"/my-files/Invoices" {:type :file :content "x"}})
                                                           :schedule! scheduled}))]
             (match? {:reason :folder-conflict :jobs 2}
                     {:reason (:reason outcome) :jobs (count jobs)})))

(defflow a-refused-schedule-is-reported-with-the-upload-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "a scheduler that fails or can't start never turns a stored file into a failure"
             [state (flow/get-state identity)
              refused (flow/invoke #(upload-with-a-stuck-copy! state {:drive (empty-drive)
                                                                      :schedule! (constantly {:exit 1 :out "" :err ""})}))
              broken (flow/invoke #(upload-with-a-stuck-copy!
                                    state {:drive (empty-drive)
                                           :schedule! (fn [] (throw (ex-info "synthetic" {:reason :command-timed-out})))}))]
             (match? {:refused {:action :store :leftover {:path string? :scheduled false}}
                      :broken {:action :store :leftover {:path string? :scheduled false}}}
                     {:refused (:outcome refused) :broken (:outcome broken)})))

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

(defn- clean-up!
  "Run the clean-up command on one folder; its outcome or refusal."
  [path]
  (try (cli/main! {:command :clean-up :settings {} :leftover-path (str path)})
       (catch clojure.lang.ExceptionInfo refusal (ex-data refusal))))

(defn- folder!
  "Create a folder below the workspace holding the given files."
  [workspace name & files]
  (let [folder (io/file workspace "proton-drive" "staging" name)]
    (.mkdirs folder)
    (doseq [file files] (spit (io/file folder file) "abc"))
    folder))

(defflow the-clean-up-command-removes-one-snapshot-folder-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "a leftover snapshot goes away, even an empty one; one already gone is fine, and its neighbours stay"
             [workspace (flow/get-state :workspace)
              leftover (flow/invoke #(folder! workspace "snapshot1" "invoice.pdf"))
              neighbour (flow/invoke #(folder! workspace "snapshot2" "other.pdf"))
              emptied (flow/invoke #(clean-up! (folder! workspace "snapshot7")))
              removed (flow/invoke #(clean-up! leftover))
              again (flow/invoke #(clean-up! leftover))]
             (match? {:emptied {:action :removed} :removed {:action :removed} :again {:action :already-gone}
                      :gone? true :neighbour ["other.pdf"]}
                     {:emptied emptied :removed removed :again again :gone? (not (.exists leftover))
                      :neighbour (vec (.list neighbour))})))

(defflow the-clean-up-command-refuses-any-other-folder-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "another folder, a link, or a snapshot folder with more than its one file is refused and left alone"
             [workspace (flow/get-state :workspace)
              transfer (flow/invoke #(folder! workspace "transfer1" "invoice.pdf"))
              crowded (flow/invoke #(folder! workspace "snapshot3" "a.pdf" "b.pdf"))
              nested (flow/invoke #(doto (folder! workspace "snapshot4") (-> (io/file "inner") .mkdir)))
              linked (flow/invoke #(let [link (io/file workspace "proton-drive" "staging" "snapshot5")]
                                     (Files/createSymbolicLink (.toPath link) (.toPath transfer)
                                                               (make-array FileAttribute 0))
                                     link))
              refusals (flow/invoke #(mapv (comp :reason clean-up!) [transfer crowded nested linked]))]
             (match? {:refusals [:not-a-snapshot :not-a-snapshot :not-a-snapshot :not-a-snapshot]
                      :left [["invoice.pdf"] 2 ["inner"]] :link? true}
                     {:refusals refusals
                      :left [(vec (.list transfer)) (count (.list crowded)) (vec (.list nested))]
                      :link? (Files/exists (.toPath linked) (into-array [LinkOption/NOFOLLOW_LINKS]))})))

(defflow a-copy-that-still-cannot-be-deleted-is-refused-flow
  {:init workspace! :cleanup delete-workspace!}
  (flow/flow "the clean-up command never claims success while the folder is still there"
             [workspace (flow/get-state :workspace)
              stuck (flow/invoke #(folder! workspace "snapshot6" "invoice.pdf"))
              refusal (flow/invoke #(with-redefs [io/delete-file (fn [_file & [silently]] silently)]
                                      (clean-up! stuck)))]
             (match? {:reason :leftover-not-removed :path (str stuck)} refusal)))
