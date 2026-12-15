(ns newsletter-unsubscribe.plugin.mail-provider
  (:require [babashka.process :as process]
            [clojure.data.json :as json]
            [clojure.string :as str]
            [newsletter-unsubscribe.logic.mail :as mail]))

(defn- provider-mail!
  "Search and read one injected provider without changing mailbox state."
  [provider search-query]
  (let [search! (:search! provider)
        read-message! (:read! provider)]
    (mapv (fn [envelope]
            (mail/normalize-message provider envelope (read-message! envelope)))
          (search! search-query))))

(defn collect-mail!
  "Collect read-only mail while isolating failures by provider."
  [providers search-query]
  (let [attempts (mapv (fn [provider]
                         (try
                           {:messages (provider-mail! provider search-query) :errors []}
                           (catch Exception exception
                             {:messages []
                              :errors [{:provider (:id provider)
                                        :error (ex-message exception)}]})))
                       providers)]
    {:messages (vec (mapcat :messages attempts))
     :errors (vec (mapcat :errors attempts))}))

(defn- expanded-command
  "Substitute provider placeholders without invoking a shell."
  [command substitutions]
  (mapv (fn [argument]
          (reduce (fn [expanded [placeholder replacement]]
                    (str/replace expanded placeholder (str replacement)))
                  argument
                  substitutions))
        command))

(defn- command-output!
  "Run one provider command with a bounded wait and process-tree cleanup."
  [command timeout-ms]
  (let [child (apply process/process {:out :string :err :string} command)
        completed (deref child timeout-ms ::timeout)]
    (when (= ::timeout completed)
      (process/destroy-tree child {:force true})
      (deref child 5000 ::reaped)
      (throw (ex-info "Mail provider command timed out" {:timeout-ms timeout-ms})))
    (when-not (zero? (:exit completed))
      (throw (ex-info "Mail provider command failed"
                      {:exit (:exit completed) :stderr (:err completed)})))
    (:out completed)))

(defn- command-json!
  "Run a provider command and decode its JSON standard output."
  [command timeout-ms]
  (json/read-str (command-output! command timeout-ms) :key-fn keyword))

(defn- search-payload
  "Require an envelope array or an object containing an envelope array."
  [payload]
  (cond
    (vector? payload) payload
    (and (map? payload) (vector? (:envelopes payload))) (:envelopes payload)
    :else (throw (ex-info "Invalid mail search payload" {:payload-type (type payload)}))))

(defn- message-payload
  "Require a valid message object with payload or envelope identity."
  [payload envelope]
  (when-not (and (map? payload)
                 (nil? (:error payload))
                 (or (:messageId payload) (:message-id payload) (:id payload)
                     (:id envelope) (:message-id envelope)))
    (throw (ex-info "Invalid mail message payload" {:payload-type (type payload)})))
  payload)

(defn command-provider!
  "Build read-only provider functions from command argv templates."
  [{:keys [search-command read-command] :as descriptor}]
  (let [timeout-ms (or (:timeout-ms descriptor) 120000)]
    (assoc descriptor
           :timeout-ms timeout-ms
           :search! (fn [search-query]
                      (-> (command-json!
                           (expanded-command search-command
                                             {"{mailbox}" (:mailbox descriptor)
                                              "{query}" (json/write-str search-query)})
                           timeout-ms)
                          search-payload))
           :read! (fn [envelope]
                    (-> (command-json!
                         (expanded-command read-command
                                           {"{mailbox}" (:mailbox descriptor)
                                            "{message-id}" (or (:id envelope) (:message-id envelope))})
                         timeout-ms)
                        (message-payload envelope))))))

(defn command-providers!
  "Build command-backed dependencies for every command descriptor."
  [provider-descriptors]
  (mapv command-provider! (filter #(= :command (:type %)) provider-descriptors)))
