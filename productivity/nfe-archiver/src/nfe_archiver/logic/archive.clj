(ns nfe-archiver.logic.archive
  (:require [clojure.string :as str]
            [nfe-archiver.logic.bill :as bill]))

(defn- suffixed-destination
  "Append a fiscal ID before the destination extension without stalling."
  [candidate fiscal-id]
  (cond
    (str/ends-with? candidate "-nfe.pdf")
    (str/replace candidate #"-nfe\.pdf$" (str "-" fiscal-id "-nfe.pdf"))

    (str/ends-with? (str/lower-case candidate) ".pdf")
    (str/replace candidate #"(?i)\.pdf$" (str "-" fiscal-id ".pdf"))

    :else
    (str candidate "-" fiscal-id ".pdf")))

(defn record-document
  "Keep one pending outbox entry for a fiscal document."
  [state {:keys [fiscal-id] :as document}]
  (if (get-in state [:archived fiscal-id])
    state
    (let [other-documents (remove #(= fiscal-id (:fiscal-id %))
                                  (mapcat vals [(:pending state) (:archived state)]))
          unique-path (loop [candidate (:remote-path document)]
                        (if (some #(= candidate (:remote-path %)) other-documents)
                          (recur (suffixed-destination candidate fiscal-id))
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

(defn saved-mail
  "A ref for each swept message with documents read and nothing left to handle."
  [messages outcomes troubled]
  (let [held (set (map :message-id troubled))
        documents (group-by :message-id (filter :entry outcomes))]
    (for [{:keys [provider envelope-id message-id] :as message} messages
          :let [found (documents message-id)]
          :when (and found
                     (not (held message-id))
                     ;; a stand-in id cannot prove which message would be marked
                     (not= message-id (str (subs (str provider) 1) ":" envelope-id)))]
      (assoc (select-keys message [:provider :envelope-id :message-id])
             :fiscal-ids (set (map (comp :fiscal-id :entry) found))))))

(defn unstored
  "Outcomes whose content will not be what the archive holds: revised or discarded copies."
  [{:keys [archived]} outcomes revised-ids]
  (filter (fn [{{:keys [fiscal-id sha256]} :entry}]
            (or (revised-ids fiscal-id)
                (some-> (get archived fiscal-id) :sha256 (not= sha256))))
          outcomes))

(defn queue-mail
  "Queue saved mail never marked, dropping swept or revised mail now to be handled."
  [{:keys [marked-mail] :as state} swept refs revised-ids]
  (let [queued (into {}
                     (remove (fn [[_ {:keys [fiscal-ids]}]] (some revised-ids fiscal-ids)))
                     (apply dissoc (:mail-to-mark state {}) (map :message-id swept)))
        unmarked (remove (comp (set marked-mail) :message-id) refs)]
    (assoc state :mail-to-mark (into queued (map (juxt :message-id identity)) unmarked))))

(defn ready-mail
  "Queued mail whose documents are archived, its bills known to owe no reminder."
  [{:keys [mail-to-mark archived]}]
  (let [settled? (fn [fiscal-id]
                   (let [document (get archived fiscal-id)]
                     (and document
                          (if (bill/bill-id? fiscal-id)
                            (false? (:remind? document))
                            true))))]
    (filter (comp #(every? settled? %) :fiscal-ids) (vals mail-to-mark))))

(defn mail-marked
  "Forget queued mail once flagged, remembering never to flag it again."
  [state message-ids]
  (-> state
      (update :mail-to-mark #(apply dissoc % message-ids))
      (update :marked-mail (fnil into #{}) message-ids)))

(defn reminders
  "Delivered bills that still owe their owner a payment reminder."
  [{:keys [archived mail-to-mark]}]
  (vec (for [[fiscal-id {:keys [remind?] :as document}] archived
             :when remind?]
         (assoc (select-keys document [:friendly-name :category :issued-on :remote-path])
                :fiscal-id fiscal-id
                :mail (some #(when ((:fiscal-ids %) fiscal-id) (dissoc % :fiscal-ids))
                            (vals mail-to-mark))))))

(defn reminded
  "Record that the reminder for one delivered bill now exists."
  [state fiscal-id]
  (when-not (get-in state [:archived fiscal-id :remind?])
    (throw (ex-info "No payment reminder is owed for this document" {:reason :no-reminder})))
  (assoc-in state [:archived fiscal-id :remind?] false))
