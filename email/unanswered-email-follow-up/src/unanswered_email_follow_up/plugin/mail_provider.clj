(ns unanswered-email-follow-up.plugin.mail-provider
  (:require [babashka.process :as process]
            [clojure.data.json :as json]
            [clojure.string :as str]
            [unanswered-email-follow-up.logic.mail :as mail]))

(defn- provider-mail!
  "Read one provider while preserving valid mail and per-envelope errors."
  [provider search-query]
  (let [search! (:search! provider)
        read-message! (:read! provider)
        attempts (mapv (fn [envelope]
                         (try
                           {:message (mail/normalize-message provider envelope (read-message! envelope)
                                                             (:own-addresses search-query))
                            :error nil}
                           (catch Exception exception
                             {:message nil
                              :error {:provider (:id provider)
                                      :envelope-id (:id envelope)
                                      :error (mail/redact-private-text (ex-message exception))}})))
                       (search! search-query))]
    {:messages (vec (keep :message attempts))
     :errors (vec (keep :error attempts))}))

(defn collect-mail!
  "Collect read-only mail while isolating failures by provider."
  [providers search-query]
  (let [attempts (mapv (fn [provider]
                         (try
                           (provider-mail! provider search-query)
                           (catch Exception exception
                             {:messages []
                              :errors [{:provider (:id provider)
                                        :error (mail/redact-private-text (ex-message exception))}]})))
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

(defn- process-group-launch
  "Wrap Linux commands in a private session when setsid is available."
  [command]
  (if (and (str/starts-with? (str/lower-case (System/getProperty "os.name")) "linux")
           (.isFile (java.io.File. "/usr/bin/setsid")))
    {:command (into ["setsid"] command) :process-group? true}
    {:command command :process-group? false}))

(defn- abort-command!
  "Kill the retained process group and cancel output readers promptly."
  [child stdout stderr group-id]
  (when group-id
    (deref (process/process {:out :string :err :string}
                            "kill" "-TERM" (str "-" group-id))
           1000 ::reaped))
  (process/destroy-tree child {:force true})
  (.close (:out child))
  (.close (:err child))
  (future-cancel stdout)
  (future-cancel stderr)
  (deref child 5000 ::reaped)
  nil)

(defn- command-output!
  "Bound provider process exit and output collection with one deadline."
  [command timeout-ms]
  (let [deadline (+ (System/nanoTime) (* timeout-ms 1000000))
        launch (process-group-launch command)
        child (apply process/process {:out :pipe :err :pipe} (:command launch))
        group-id (when (:process-group? launch) (.pid (.toHandle (:proc child))))
        stdout (future (slurp (:out child)))
        stderr (future (slurp (:err child)))
        remaining-ms (fn [] (max 1 (long (/ (- deadline (System/nanoTime)) 1000000))))
        completed (deref child (remaining-ms) ::timeout)]
    (when (= ::timeout completed)
      (abort-command! child stdout stderr group-id)
      (throw (ex-info "Mail provider command timed out" {:timeout-ms timeout-ms})))
    (let [out (deref stdout (remaining-ms) ::timeout)
          err (deref stderr (remaining-ms) ::timeout)]
      (when (or (= ::timeout out) (= ::timeout err))
        (abort-command! child stdout stderr group-id)
        (throw (ex-info "Mail provider output timed out" {:timeout-ms timeout-ms})))
      (when-not (zero? (:exit completed))
        (throw (ex-info "Mail provider command failed"
                        {:exit (:exit completed) :stderr err})))
      out)))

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
  "Require matching identities and a nonblank sender in provider reads."
  [payload envelope]
  (let [sender (or (:from payload) (:from envelope))
        sender (if (sequential? sender) (first sender) sender)
        sender-email (:email sender)
        payload-rfc-id (or (:messageId payload) (:message-id payload))
        envelope-rfc-id (or (:messageId envelope) (:message-id envelope))]
    (when-not (and (map? payload)
                   (nil? (:error payload))
                   (or payload-rfc-id (:id payload) (:id envelope) (:message-id envelope))
                   (or (nil? (:id payload)) (nil? (:id envelope))
                       (= (:id payload) (:id envelope)))
                   (or (nil? payload-rfc-id) (nil? envelope-rfc-id)
                       (= payload-rfc-id envelope-rfc-id))
                   (string? sender-email)
                   (not (str/blank? sender-email)))
      (throw (ex-info "Invalid mail message payload" {:payload-type (type payload)})))
    payload))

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
