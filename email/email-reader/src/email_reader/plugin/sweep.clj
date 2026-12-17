(ns email-reader.plugin.sweep
  (:require [clojure.java.io :as io]
            [email-reader.plugin.config :as config]
            [email-reader.plugin.mailbox :as mailbox]))

(defn- provider-collection!
  "Collect one configured provider, isolating its failure as a search gap."
  [reader provider-id {:keys [query-terms max-envelopes max-pages]}]
  (try
    (let [{:keys [descriptor provider]} (config/configured-provider reader provider-id)]
      (select-keys (mailbox/collect! provider descriptor {:query-terms query-terms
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

(defn- staged-attempt!
  "Collect one provider from a staged MCP file, deleting the file whatever happens."
  [reader provider-id staged-file search]
  (try
    (provider-collection! (assoc-in reader [:providers provider-id :staged-file] staged-file) provider-id search)
    (finally
      (io/delete-file staged-file true))))

(defn read-providers!
  "Canonical messages from the named providers, or one staged provider, with gaps."
  [{:keys [reader-config providers] :as search} {:keys [provider staged-file]}]
  (let [reader (config/settings! reader-config)
        provider-ids (if provider [provider] providers)
        attempts (cond
                   staged-file [(staged-attempt! reader provider staged-file search)]
                   (empty? provider-ids) [{:gaps [{:gap :providers-not-configured}]}]
                   :else (mapv #(provider-attempt! reader % search) provider-ids))]
    {:messages (into [] (mapcat :messages) attempts)
     :gaps (into [] (mapcat :gaps) attempts)
     :awaiting-staging (into [] (keep :awaiting) attempts)}))
