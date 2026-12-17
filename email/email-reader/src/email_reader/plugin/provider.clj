(ns email-reader.plugin.provider)

(defprotocol MailProvider
  "Read-only access to one mailbox of one mail account."
  (envelope-page [provider query-terms page-token]
    "One page of envelopes matching the query: {:envelopes :next-page :gaps}. A nil token is the first page.")
  (read-message [provider envelope]
    "The provider's full read of one envelope's message, without changing its flags.")
  (attachment-bytes [provider envelope attachment-id]
    "The decoded bytes of one attachment of the envelope's message.")
  (page-support? [provider]
    "True when the provider can continue a search past its first page."))
