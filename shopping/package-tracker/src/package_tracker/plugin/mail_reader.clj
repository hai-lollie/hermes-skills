(ns package-tracker.plugin.mail-reader
  (:require [clojure.java.io :as io]
            [email-reader.plugin.config :as reader-config]
            [email-reader.plugin.mailbox :as mailbox]
            [package-tracker.logic.mail :as mail]))

(defn- provider-mail!
  "Collect one provider through email-reader as tracker messages and coverage gaps."
  [reader provider-id {:keys [lookback-days query-terms max-envelopes]}]
  (let [{:keys [descriptor provider]} (reader-config/configured-provider reader provider-id)
        collected (mailbox/collect! provider descriptor {:query-terms (mail/search-terms lookback-days query-terms)
                                                         :max-envelopes max-envelopes
                                                         :max-pages 100})]
    {:messages (mapv mail/tracker-message (:messages collected))
     :gaps (:gaps collected)}))

(defn- provider-attempt!
  "Read one provider, isolating its failure; MCP providers wait for staged mail."
  [reader provider-id mail-settings]
  (if (= :mcp (get-in reader [:providers provider-id :type]))
    {:awaiting provider-id}
    (try
      (provider-mail! reader provider-id mail-settings)
      (catch Exception failure
        {:gaps [{:provider provider-id :gap :search-failed :error (ex-message failure)}]}))))

(defn- staged-attempt!
  "Read one provider from the agent's staged MCP file, deleting the file whatever happens."
  [reader provider-id staged-file mail-settings]
  (try
    (provider-mail! (assoc-in reader [:providers provider-id :staged-file] staged-file) provider-id mail-settings)
    (catch Exception failure
      {:gaps [{:provider provider-id :gap :search-failed :error (ex-message failure)}]})
    (finally
      (io/delete-file staged-file true))))

(defn fetch-mail!
  "Read the configured providers, or one staged provider, as tracker messages."
  [mail-settings {:keys [provider staged-file]}]
  (let [reader (reader-config/settings! (:reader-config mail-settings))
        provider-ids (if provider [provider] (:providers mail-settings))
        attempts (cond
                   staged-file [(staged-attempt! reader provider staged-file mail-settings)]
                   (empty? provider-ids) [{:gaps [{:gap :providers-not-configured}]}]
                   :else (mapv #(provider-attempt! reader % mail-settings) provider-ids))]
    (merge {:messages (into [] (mapcat :messages) attempts)
            :awaiting-staging (into [] (keep :awaiting) attempts)}
           (mail/sweep-outcome (into [] (mapcat :gaps) attempts)))))
