(ns nfe-archiver.delivery-outcomes-flow-test
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [nfe-archiver.plugin.cli :as cli]
            [nfe-archiver.plugin.state-store :as store]
            [nfe-archiver.workspace :as workspace]))

(def ^:private verified-at "2026-12-14T18:00:00-03:00")

(defn- pending-documents!
  "Save one pending entry with a local PDF per fiscal ID; return settings and paths."
  [destination fiscal-ids]
  (let [directory (workspace/workspace! "nfe-outcomes")
        settings {:destination destination
                  :runtime-dir directory
                  :state-file (str directory "/archive.edn")
                  :tempfile (str directory "/archive.edn.tmp")
                  :plan-file (str directory "/pending.edn")}
        entries (into {} (for [fiscal-id fiscal-ids
                               :let [local-path (str directory "/" fiscal-id ".pdf")]]
                           (do (spit local-path (str "content of " fiscal-id))
                               [fiscal-id {:fiscal-id fiscal-id
                                           :local-path local-path
                                           :sha256 (store/file-sha256! local-path)
                                           :remote-path (str "Invoices/" fiscal-id ".pdf")}])))]
    (store/save-state! (:state-file settings) (:tempfile settings) {:pending entries :archived {}})
    {:settings settings :entries entries}))

(defn- quietly [f]
  (binding [*out* (java.io.StringWriter.)] (f)))

(deftest an-entry-without-a-local-pdf-can-be-acknowledged-test
  (let [{:keys [settings entries]} (pending-documents! {:type :proton-drive :root "Invoices"} ["a"])
        {:keys [sha256 remote-path]} (get entries "a")
        state-file (:state-file settings)]
    (store/save-state! state-file (:tempfile settings)
                       (update-in (store/read-state! state-file) [:pending "a"] dissoc :local-path))
    (is (= {:pending 0 :archived 1}
           (quietly #(cli/main! {:command :ack :fiscal-id "a" :sha256 sha256 :remote-path remote-path
                                 :verified-at verified-at :destination-confirmed true :settings settings}))))))

(deftest a-failed-upload-counts-as-delivered-only-for-the-archived-destination-test
  (let [{:keys [settings entries]} (pending-documents! {:type :injected :root "Invoices"} ["a"])
        state-file (:state-file settings)
        archived-elsewhere (assoc (dissoc (get entries "a") :local-path) :remote-path "Invoices/older/a.pdf")]
    (store/save-state! state-file (:tempfile settings)
                       (assoc-in (store/read-state! state-file) [:archived "a"] archived-elsewhere))
    (is (match? {:delivered 0 :needs-review 1}
                (quietly #(cli/main! {:command :deliver :settings settings :verified-at verified-at
                                      :upload! (fn [_document] (throw (java.io.IOException. "offline")))
                                      :verify! (fn [_evidence] {:verified true})}))))
    (is (.exists (io/file (get-in entries ["a" :local-path]))))))

(deftest a-pdf-edited-after-its-upload-is-reported-as-changed-test
  (let [{:keys [settings entries]} (pending-documents! {:type :injected :root "Invoices"} ["a"])
        local-path (get-in entries ["a" :local-path])
        save! store/save-state!
        summary (with-redefs [store/save-state! (fn [path tempfile state]
                                                  (save! path tempfile state)
                                                  (when (= path (:state-file settings))
                                                    (spit local-path "edited by hand")))]
                  (quietly #(cli/main! {:command :deliver :settings settings :verified-at verified-at
                                        :upload! (fn [_document] {:status :uploaded})
                                        :verify! (fn [_evidence] {:verified true})})))]
    (is (match? {:delivered 1 :cleanup-errors [{:reason :changed-local-pdf :local-path local-path}]} summary))
    (is (= "edited by hand" (slurp local-path)))))

(deftest a-drive-cli-lost-for-one-document-is-counted-test
  (let [{:keys [settings]} (pending-documents! {:type :injected :root "Invoices"} ["a" "b"])]
    (is (match? {:browser-required 1 :drive-cli-unavailable 1 :needs-review 1}
                (quietly #(cli/main! {:command :deliver :settings settings :verified-at verified-at
                                      :upload! (fn [{:keys [fiscal-id]}]
                                                 (if (= "a" fiscal-id)
                                                   (throw (ex-info "Drive CLI gone" {:reason :drive-cli-unavailable}))
                                                   {:status :needs-review}))
                                      :verify! (fn [_evidence] {:verified true})}))))))
