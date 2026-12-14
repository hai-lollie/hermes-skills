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
  "Run one provider argv vector and return standard output."
  [command]
  (let [completed (apply process/shell {:out :string :err :string :continue true} command)]
    (when-not (zero? (:exit completed))
      (throw (ex-info "Mail provider command failed"
                      {:exit (:exit completed) :stderr (:err completed)})))
    (:out completed)))

(defn- command-json!
  "Run a provider command and decode its JSON standard output."
  [command]
  (json/read-str (command-output! command) :key-fn keyword))

(defn command-provider!
  "Build read-only provider functions from command argv templates."
  [{:keys [search-command read-command] :as descriptor}]
  (assoc descriptor
         :search! (fn [search-query]
                    (let [payload (command-json!
                                   (expanded-command search-command
                                                     {"{mailbox}" (:mailbox descriptor)
                                                      "{query}" (json/write-str search-query)}))]
                      (if (map? payload) (:envelopes payload) payload)))
         :read! (fn [envelope]
                  (command-json!
                   (expanded-command read-command
                                     {"{mailbox}" (:mailbox descriptor)
                                      "{message-id}" (or (:id envelope) (:message-id envelope))})))))

(defn command-providers!
  "Build command-backed dependencies for every command descriptor."
  [provider-descriptors]
  (mapv command-provider! (filter #(= :command (:type %)) provider-descriptors)))
