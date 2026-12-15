(ns nfe-archiver.plugin.himalaya
  (:require [babashka.process :as process]
            [clojure.data.json :as json]
            [nfe-archiver.logic.mail-message :as mail-message])
  (:import [java.util Base64]))

(defn- normalize-message
  "Keep only the mail fields needed by the archive workflow."
  [envelope message]
  (assoc (select-keys message [:subject :from :date :text :html :parts])
         :id (:id envelope)
         :message-id (or (:messageId message) (:messageId envelope) (:id envelope))))

(defn- fiscal-candidate?
  "Keep messages with a PDF attachment or a fiscal-document link."
  [message]
  (or (some #(= "application/pdf" (:mime %)) (:parts message))
      (seq (mail-message/fiscal-links message))))

(defn- search-query!
  "Read every page of one query immediately and without changing flags."
  [{:keys [search! read!]} query]
  (loop [page-token nil messages []]
    (let [{:keys [envelopes nextPage]} (search! query page-token)
          collected (into messages (map (fn [envelope]
                                          (normalize-message envelope (read! envelope)))
                                        envelopes))]
      (if nextPage
        (recur nextPage collected)
        collected))))

(defn collect-candidates!
  "Collect unique fiscal candidates while isolating failures by query."
  [provider queries]
  (let [attempts (mapv (fn [query]
                         (try
                           {:messages (search-query! provider query) :errors []}
                           (catch Exception exception
                             {:messages [] :errors [{:query query :error (ex-message exception)}]})))
                       queries)
        messages (reduce (fn [unique message]
                           (if (contains? unique (:message-id message))
                             unique
                             (assoc unique (:message-id message) message)))
                         {}
                         (filter fiscal-candidate? (mapcat :messages attempts)))]
    {:messages (vec (vals messages))
     :errors (vec (mapcat :errors attempts))}))

(defn- command-json!
  "Run one read-only Himalaya command and decode its JSON output."
  [command]
  (let [completed (apply process/shell {:out :string :err :string :continue true} command)]
    (when-not (zero? (:exit completed))
      (throw (ex-info "Himalaya read command failed" {:reason :mail-command-failed})))
    (json/read-str (:out completed) :key-fn keyword)))

(defn himalaya-provider!
  "Build read-only search and attachment functions for one mail account."
  [account mailbox]
  {:search! (fn [query page-token]
              (command-json!
               (cond-> ["himalaya" "envelope" "search" "--account" account
                        "--mailbox" mailbox "--sort" "newest-first" "--page-size" "100" "--json" query]
                 page-token (into ["--page-token" page-token]))))
   :read! (fn [envelope]
            (command-json! ["himalaya" "message" "read" "--account" account
                            "--mailbox" mailbox "--json" (str (:id envelope))]))
   :attachment-bytes! (fn [message attachment]
                        (let [payload (command-json!
                                       ["himalaya" "attachment" "download" "--account" account
                                        "--mailbox" mailbox "--stdout" "--json"
                                        (str (:id message)) (str (:id attachment))])]
                          (.decode (Base64/getDecoder) ^String (:data payload))))})
