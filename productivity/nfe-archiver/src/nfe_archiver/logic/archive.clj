(ns nfe-archiver.logic.archive
  (:require [clojure.string :as str]))

(defn record-document
  "Keep one pending outbox entry for a fiscal document."
  [state {:keys [fiscal-id] :as document}]
  (if (get-in state [:archived fiscal-id])
    state
    (let [other-documents (remove #(= fiscal-id (:fiscal-id %))
                                  (mapcat vals [(:pending state) (:archived state)]))
          unique-path (loop [candidate (:remote-path document)]
                        (if (some #(= candidate (:remote-path %)) other-documents)
                          (recur (str/replace candidate #"-nfe\.pdf$"
                                              (str "-" fiscal-id "-nfe.pdf")))
                          candidate))]
      (update state :pending (fnil assoc {}) fiscal-id
              (assoc document :remote-path unique-path)))))

(defn acknowledge-document
  "Mark a pending document archived after destination verification."
  [state fiscal-id verification]
  (let [document (get-in state [:pending fiscal-id])]
    (when-not document
      (throw (ex-info "Only a pending fiscal document can be acknowledged"
                      {:reason :not-pending})))
    (-> state
        (update :pending dissoc fiscal-id)
        (update :archived (fnil assoc {}) fiscal-id (merge (dissoc document :local-path) verification)))))
