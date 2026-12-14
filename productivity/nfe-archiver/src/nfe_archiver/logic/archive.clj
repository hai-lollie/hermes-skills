(ns nfe-archiver.logic.archive)

(defn record-document
  "Keep one pending outbox entry for a fiscal document."
  [state {:keys [fiscal-id] :as document}]
  (update state :pending (fnil assoc {}) fiscal-id document))
