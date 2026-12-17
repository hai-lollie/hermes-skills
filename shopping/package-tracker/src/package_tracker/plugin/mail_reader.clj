(ns package-tracker.plugin.mail-reader
  (:require [email-reader.logic.query :as query]
            [email-reader.plugin.sweep :as sweep]
            [package-tracker.logic.mail :as mail]))

(defn fetch-mail!
  "Read the configured providers, or one staged provider, as tracker messages."
  [{:keys [lookback-days query-terms] :as mail-settings} options]
  (let [swept (sweep/read-providers! (assoc mail-settings :query-terms (query/lookback-and-any-term lookback-days query-terms))
                                     options)]
    (merge {:messages (mapv mail/tracker-message (:messages swept))
            :awaiting-staging (:awaiting-staging swept)}
           (mail/sweep-outcome (:gaps swept)))))
