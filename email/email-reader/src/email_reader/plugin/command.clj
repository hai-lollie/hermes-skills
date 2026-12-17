(ns email-reader.plugin.command
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
            [email-reader.logic.pagination :as pagination]
            [email-reader.logic.payload :as payload]
            [email-reader.plugin.process :as process]
            [email-reader.plugin.provider :as provider]
            [email-reader.plugin.retry :as retry]))

(def ^:private page-placeholders #{"{page}" "{page-token}"})

(defn- option-flag?
  "True when an argv entry names an option."
  [argument]
  (str/starts-with? (str argument) "-"))

(defn- argv
  "Fill each placeholder; a blank value drops its argument and the option flag before it."
  [template values]
  (let [template (vec template)
        blank? (fn [argument] (and (contains? values argument) (str/blank? (str (get values argument)))))
        dropped (into #{}
                      (mapcat (fn [index]
                                (if (and (pos? index) (option-flag? (nth template (dec index))))
                                  [index (dec index)]
                                  [index])))
                      (filter #(blank? (nth template %)) (range (count template))))]
    (into []
          (keep-indexed (fn [index argument]
                          (when-not (dropped index)
                            (str/replace (str argument) #"\{[a-z-]+\}"
                                         #(if (contains? values %) (str (get values %)) %)))))
          template)))

(defn- page-token-refused?
  "True when a failed command's standard error or output names a refused page token."
  [{:keys [stderr stdout]}]
  (or (pagination/page-token-rejected? stderr)
      (pagination/page-token-rejected? stdout)))

(defn- command-json!
  "Run one filled argv template, retrying a failed run, and decode its JSON output."
  [template values timeout-ms retry refused?]
  (json/read-str (retry/with-retry! retry
                   #(retry/marking-page-token-refusal!
                     refused?
                     (fn [] (process/command-output! (argv template values) {:timeout-ms timeout-ms}))))
                 :key-fn keyword))

(defrecord CommandProvider [mailbox search-command read-command timeout-ms retry]
  provider/MailProvider
  (envelope-page [_ query-terms page-token sort]
    (payload/listing
     (command-json! search-command
                    {"{mailbox}" mailbox
                     "{sort}" (name sort)
                     "{query-terms}" (str/join " " query-terms)
                     "{query}" (json/write-str {:query-terms query-terms})
                     "{page}" (or page-token "1")
                     "{page-token}" page-token}
                    timeout-ms
                    retry
                    page-token-refused?)))
  (read-message [_ envelope]
    (payload/message-for-envelope
     (command-json! read-command
                    {"{mailbox}" mailbox
                     "{message-id}" (or (:id envelope) (:messageId envelope) (:message-id envelope))}
                    timeout-ms
                    retry
                    (constantly false))
     envelope))
  (attachment-bytes [_ _ _]
    (throw (ex-info "Mail provider cannot read attachments" {:provider-type :command})))
  (page-support? [_]
    (boolean (some #(some (fn [placeholder] (str/includes? (str %) placeholder)) page-placeholders)
                   search-command))))

(defn command-provider
  "A provider running filled argv templates, never through a shell."
  [{:keys [mailbox search-command read-command timeout-ms]} settings]
  (->CommandProvider mailbox search-command read-command
                     (or timeout-ms (get-in settings [:himalaya :timeout-ms]) 120000)
                     (:retry settings)))
