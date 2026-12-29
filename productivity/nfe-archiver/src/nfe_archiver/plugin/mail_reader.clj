(ns nfe-archiver.plugin.mail-reader
  (:require [email-reader.plugin.config :as reader-config]
            [email-reader.plugin.mailbox :as mailbox]
            [email-reader.plugin.provider :as provider]
            [nfe-archiver.logic.mail-message :as mail-message]))

(def ^:private coverage-gaps
  "Gaps from a reached cap; every other gap, a kind added later included, is an error."
  #{:envelope-cap-reached :page-cap-reached})

(defn configured-providers!
  "The email-reader providers named in the mail settings, refused when none is named."
  [{:keys [reader-config providers]}]
  (when (empty? providers)
    (throw (ex-info "Set :mail :providers to the email-reader providers to read, in config.local.edn"
                    {:reason :no-mail-providers :setting [:mail :providers]})))
  (let [reader (reader-config/settings! reader-config)]
    (mapv #(reader-config/configured-provider reader %) providers)))

(defn- query-collection!
  "One provider's messages for one query; gaps name the query only by its position."
  [{:keys [descriptor provider]} [query-number query] max-envelopes]
  (try
    (let [collected (mailbox/collect! provider descriptor {:query-terms [query]
                                                           :max-envelopes max-envelopes
                                                           :max-pages 100})]
      {:messages (:messages collected)
       :gaps (mapv #(assoc % :query-number query-number) (:gaps collected))})
    (catch Exception failure
      {:gaps [{:provider (:id descriptor) :query-number query-number
               :gap :search-failed :error (ex-message failure)}]})))

(defn fiscal-candidates!
  "Fiscal candidates from every provider and query, once each, with errors and coverage."
  [mail-providers queries max-envelopes]
  (let [attempts (for [mail mail-providers
                       query (map-indexed (fn [index text] [(inc index) text]) queries)]
                   (assoc (query-collection! mail query max-envelopes) :mail (:provider mail)))
        candidates (for [{:keys [messages mail]} attempts
                         message (map mail-message/fiscal-message messages)
                         :when (mail-message/fiscal-candidate? message)]
                     {:message message :mail mail})
        gaps (mapcat :gaps attempts)]
    {:candidates (first (reduce (fn [[kept seen] candidate]
                                  (let [identity (get-in candidate [:message :message-id])]
                                    (if (seen identity)
                                      [kept seen]
                                      [(conj kept candidate) (conj seen identity)])))
                                [[] #{}]
                                candidates))
     :errors (filterv #(not (coverage-gaps (:gap %))) gaps)
     :coverage (filterv #(coverage-gaps (:gap %)) gaps)}))

(defn attachment-bytes!
  "The bytes of one attachment, read from the provider that listed the candidate."
  [{:keys [message mail]} attachment]
  (provider/attachment-bytes mail {:id (:envelope-id message)} (:id attachment)))

(defn mark-read!
  "Flag one queued message as read through the provider that listed it."
  [mail-providers {:keys [provider envelope-id message-id]}]
  (let [listed-by (first (filter #(= provider (get-in % [:descriptor :id])) mail-providers))]
    (provider/mark-read! (:provider listed-by) {:id envelope-id :message-id message-id})))
