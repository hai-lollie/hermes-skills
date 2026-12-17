(ns nfe-archiver.scripted-mail
  (:require [email-reader.plugin.provider :as provider]))

(defrecord ScriptedMail [search read attachment]
  provider/MailProvider
  (envelope-page [_ query-terms page-token _] (search query-terms page-token))
  (read-message [_ envelope] (read envelope))
  (attachment-bytes [_ envelope attachment-id] (attachment envelope {:id attachment-id}))
  (page-support? [_] true))

(defn mail-provider
  "A configured test provider: a search fn (terms, token), a read fn (envelope) and an attachment fn."
  [{:keys [search read attachment envelopes]}]
  {:descriptor {:id :scripted :mailbox "All Mail"}
   :provider (->ScriptedMail (or search (fn [_ _] {:envelopes envelopes :next-page nil :gaps []}))
                             read
                             (or attachment (fn [_ _] (byte-array 0))))})
