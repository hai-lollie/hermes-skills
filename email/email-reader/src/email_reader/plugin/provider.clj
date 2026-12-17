(ns email-reader.plugin.provider)

(defprotocol MailProvider
  "Read-only access to one mailbox of one mail account."
  (envelope-page [provider query-terms page-token sort]
    "One page of envelopes in :newest-first or :oldest-first order; nil asks for page one.")
  (read-message [provider envelope]
    "The provider's full read of one envelope's message, without changing its flags.")
  (attachment-bytes [provider envelope attachment-id]
    "The decoded bytes of one attachment of the envelope's message.")
  (page-support? [provider]
    "True when the provider can continue a search past its first page."))
