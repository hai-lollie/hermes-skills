(ns nfe-archiver.scripted-mail
  (:require [email-reader.plugin.provider :as provider]))

(defrecord ScriptedMail [search read attachment mark page-support?]
  provider/MailProvider
  (envelope-page [_ query-terms page-token _] (search query-terms page-token))
  (read-message [_ envelope] (read envelope))
  (attachment-bytes [_ envelope attachment-id] (attachment envelope {:id attachment-id}))
  (page-support? [_] page-support?)
  provider/MailMarker
  (mark-read! [_ envelope] (mark envelope)))

(defn mail-provider
  "A configured test provider: search (terms, token), read, attachment and mark (envelope) fns."
  [{:keys [search read attachment mark envelopes page-support?] :or {page-support? true}}]
  {:descriptor {:id :scripted :mailbox "All Mail"}
   :provider (->ScriptedMail (or search (fn [_ _] {:envelopes envelopes :next-page nil :gaps []}))
                             read
                             (or attachment (fn [_ _] (byte-array 0)))
                             (or mark (fn [_] nil))
                             page-support?)})
