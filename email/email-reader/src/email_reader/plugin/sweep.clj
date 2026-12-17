(ns email-reader.plugin.sweep
  (:require [clojure.java.io :as io]
            [email-reader.plugin.config :as config]
            [email-reader.plugin.mailbox :as mailbox]))

(def ^:private coverage-gaps
  "Gaps from a reached cap, which limit coverage without losing mail; every other gap is an error."
  #{:envelope-cap-reached :page-cap-reached :resume-anchor-missing})

(defn- provider-collection!
  "Collect one configured provider, isolating its failure as a search gap."
  [reader provider-id {:keys [query-terms sort max-envelopes max-pages]}]
  (try
    (let [{:keys [descriptor provider]} (config/configured-provider reader provider-id)]
      (select-keys (mailbox/collect! provider descriptor {:query-terms query-terms
                                                          :sort (or sort :newest-first)
                                                          :max-envelopes max-envelopes
                                                          :max-pages (or max-pages 100)})
                   [:messages :gaps]))
    (catch Exception failure
      {:gaps [{:provider provider-id :gap :search-failed :error (ex-message failure)}]})))

(defn- provider-attempt!
  "Collect one provider, unless it is an MCP provider still waiting for staged mail."
  [reader provider-id search]
  (if (= :mcp (get-in reader [:providers provider-id :type]))
    {:awaiting provider-id}
    (provider-collection! reader provider-id search)))

(defn- attempts!
  "Each provider's collection, or the one staged provider's, as raw attempts."
  [{:keys [reader-config providers] :as search} {:keys [provider staged-file]}]
  (let [reader (config/settings! reader-config)
        provider-ids (if provider [provider] providers)]
    (cond
      staged-file [(provider-collection! (assoc-in reader [:providers provider :staged-file] staged-file)
                                         provider search)]
      (empty? provider-ids) [{:gaps [{:gap :providers-not-configured}]}]
      :else (mapv #(provider-attempt! reader % search) provider-ids))))

(defn- staged-file-cleanup!
  "Delete the staged mail file; a file still on disk afterwards is an error gap."
  [provider staged-file]
  (io/delete-file staged-file true)
  (when (.exists (io/file staged-file))
    [{:provider provider :gap :staged-file-kept}]))

(defn read-providers!
  "Messages from the named providers, or one staged provider, with errors and coverage."
  [search {:keys [provider staged-file] :as options}]
  (let [attempted (try
                    {:attempts (attempts! search options)}
                    (catch Exception failure
                      {:failure failure}))
        cleanup-gaps (when staged-file (staged-file-cleanup! provider staged-file))]
    (when-let [failure (:failure attempted)]
      (throw (if cleanup-gaps
               (ex-info "Mail sweep failed" {:gaps cleanup-gaps} failure)
               failure)))
    (let [attempts (:attempts attempted)
          gaps (into (into [] (mapcat :gaps) attempts) cleanup-gaps)]
      {:messages (into [] (mapcat :messages) attempts)
       :errors (filterv #(not (coverage-gaps (:gap %))) gaps)
       :coverage (filterv #(coverage-gaps (:gap %)) gaps)
       :awaiting-staging (into [] (keep :awaiting) attempts)})))
