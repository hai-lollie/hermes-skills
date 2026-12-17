(ns newsletter-unsubscribe.plugin.mail-reader
  (:require [email-reader.logic.query :as query]
            [email-reader.plugin.sweep :as sweep]
            [newsletter-unsubscribe.logic.mail :as mail]))

(defn fetch-mail!
  "Read the configured providers, or one staged provider, as newsletter messages."
  [lookback-days {:keys [query-terms] :as mail-settings} options]
  (let [swept (sweep/read-providers! (assoc mail-settings :query-terms (query/lookback-and-any-term lookback-days query-terms))
                                     options)]
    (assoc swept :messages (mapv mail/newsletter-message (:messages swept)))))
