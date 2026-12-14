(ns nfe-archiver.logic.archive)

(defn record-document
  "Keep one pending outbox entry for a fiscal document."
  [state {:keys [fiscal-id] :as document}]
  (if (get-in state [:archived fiscal-id])
    state
    (update state :pending (fnil assoc {}) fiscal-id document)))

(defn acknowledge-document
  "Mark a pending document archived after destination verification."
  [state fiscal-id verification]
  (let [document (get-in state [:pending fiscal-id])]
    (when-not document
      (throw (ex-info "Only a pending fiscal document can be acknowledged"
                      {:reason :not-pending})))
    (-> state
        (update :pending dissoc fiscal-id)
        (update :archived (fnil assoc {}) fiscal-id (merge document verification)))))
