(ns email-reader.plugin.himalaya
  (:require [clojure.data.json :as json]
            [email-reader.logic.payload :as payload]
            [email-reader.plugin.process :as process]
            [email-reader.plugin.provider :as provider]
            [email-reader.plugin.retry :as retry])
  (:import [java.util Base64]))

(def ^:private partial-listing-exit
  "Himalaya exits 3 when a listing names envelopes it could not read."
  3)

(defn- page-token-invalid?
  "True when a failed himalaya run printed JSON with its page-token-invalid error code."
  [{:keys [stdout]}]
  (= "page-token-invalid"
     (:code (try
              (json/read-str (str stdout) :key-fn keyword)
              (catch Exception _ nil)))))

(defn- himalaya!
  "Run one himalaya subcommand for the account and answer what it printed."
  [{:keys [command timeout-ms retry]} subcommand arguments accepted-exits refused?]
  (retry/with-retry! retry
    #(retry/marking-page-token-refusal!
      refused?
      (fn []
        (process/command-output! (into [command] (concat subcommand arguments))
                                 {:timeout-ms timeout-ms :accepted-exits accepted-exits})))))

(defn- himalaya-json!
  "Run one read-only himalaya subcommand for the account and decode its JSON output."
  [cli subcommand arguments accepted-exits refused?]
  (json/read-str (himalaya! cli subcommand arguments accepted-exits refused?) :key-fn keyword))

(defrecord HimalayaProvider [account mailbox cli]
  provider/MailProvider
  (envelope-page [_ query-terms page-token sort]
    (payload/listing
     (himalaya-json! cli ["envelope" "search"]
                     (concat ["--account" account "--mailbox" mailbox
                              "--page-size" (str (:page-size cli)) "--sort" (name sort) "--json"]
                             (when page-token ["--page-token" page-token])
                             ["--"] query-terms)
                     #{0 partial-listing-exit}
                     page-token-invalid?)))
  (read-message [_ envelope]
    (payload/message-for-envelope
     (himalaya-json! cli ["message" "read"]
                     ["--account" account "--mailbox" mailbox "--json" (str (:id envelope))]
                     #{0}
                     (constantly false))
     envelope))
  (attachment-bytes [_ envelope attachment-id]
    (let [part (himalaya-json! cli ["attachment" "download"]
                               ["--account" account "--mailbox" mailbox "--stdout" "--json"
                                (str (:id envelope)) (str attachment-id)]
                               #{0}
                               (constantly false))]
      (.decode (Base64/getDecoder) ^String (:data part))))
  (page-support? [_] true)
  provider/MailMarker
  (mark-read! [this envelope]
    ;; the read refuses an id that now holds another message; a write also needs both to be named
    (when-not (payload/identified? (provider/read-message this envelope) envelope)
      (throw (ex-info "Cannot confirm the message identity" {:envelope-id (:id envelope)})))
    (himalaya! cli ["flag" "add"]
               ["--account" account "--mailbox" mailbox "--flag" "seen" "--json" (str (:id envelope))]
               #{0}
               (constantly false))
    nil))

(defn himalaya-provider
  "A provider for one himalaya account and mailbox, with shared CLI and retry settings."
  [{:keys [account mailbox]} settings]
  (->HimalayaProvider account mailbox (assoc (:himalaya settings) :retry (:retry settings))))
