(ns unanswered-email-follow-up.plugin.mail-provider
  (:require [babashka.process :as process]
            [clojure.data.json :as json]
            [clojure.string :as str]
            [unanswered-email-follow-up.logic.backfill :as backfill]
            [unanswered-email-follow-up.logic.mail :as mail]))

(defn- page-token-rejected?
  "Recognize provider rejection evidence without treating outages as token errors."
  [exception]
  (let [stderr (:stderr (ex-data exception))]
    (boolean
     (and (string? stderr)
          (re-find (re-pattern
                    (str "(?i)\\b(?:(?:bad|invalid|expired|rejected)\\s+"
                         "(?:page\\s+)?token|(?:page\\s+)?token\\s+"
                         "(?:was\\s+)?(?:rejected|expired|invalid))\\b"))
                   stderr)))))

(defn- search-error
  "Sanitize a search failure and retain only explicit page-token rejection evidence."
  [provider exception]
  (cond-> {:provider (:id provider)
           :phase :search
           :error (mail/redact-private-text (ex-message exception))}
    (page-token-rejected? exception) (assoc :page-token-rejected? true)))

(defn- provider-mail!
  "Read one provider while preserving valid mail and per-envelope errors."
  [provider search-query]
  (let [search! (:search! provider)
        read-message! (:read! provider)
        search-result (if (= :command (:type provider))
                        (search! search-query (:incremental-cursor provider))
                        (search! search-query))
        envelopes (if (map? search-result) (:envelopes search-result) search-result)
        search-errors (if (map? search-result) (:errors search-result) [])
        attempts (mapv (fn [envelope]
                         (try
                           {:message (mail/normalize-message provider envelope (read-message! envelope)
                                                             (:own-addresses search-query))
                            :error nil}
                           (catch Exception exception
                             {:message nil
                              :error {:provider (:id provider)
                                      :phase :read
                                      :envelope-id (:id envelope)
                                      :error (mail/redact-private-text (ex-message exception))}})))
                       envelopes)]
    {:messages (vec (keep :message attempts))
     :errors (vec (concat search-errors (keep :error attempts)))
     :anchor-found? (when (map? search-result) (:anchor-found? search-result))
     :next-page (when (map? search-result) (:next-page search-result))
     :page-complete? (when (map? search-result) (:page-complete? search-result))
     :history-exhausted? (if (map? search-result) (:history-exhausted? search-result) true)}))

(defn collect-mail!
  "Collect read-only mail while isolating failures by provider."
  [providers search-query]
  (let [attempts (mapv (fn [provider]
                         (try
                           (provider-mail! provider search-query)
                           (catch Exception exception
                             {:messages []
                              :errors [(search-error provider exception)]})))
                       providers)]
    {:messages (vec (mapcat :messages attempts))
     :errors (vec (mapcat :errors attempts))
     :anchor-found? (:anchor-found? (first attempts))
     :next-page (some :next-page attempts)
     :page-complete? (:page-complete? (first attempts))
     :search-metadata (into {}
                            (map (fn [provider attempt]
                                   [[(:id provider) (:mailbox provider)]
                                    (select-keys attempt [:anchor-found? :next-page :page-complete?])])
                                 providers attempts))
     :history-exhausted? (every? #(true? (:history-exhausted? %)) attempts)}))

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
    (vector? payload) {:envelopes payload :next-page nil}
    (and (map? payload) (vector? (:envelopes payload))) {:envelopes (:envelopes payload)
                                                         :next-page (:nextPage payload)}
    :else (throw (ex-info "Invalid mail search payload" {:payload-type (type payload)}))))

(defn- message-payload
  "Require matching identities and a nonblank sender in provider reads."
  [payload envelope]
  (let [sender (or (:from payload) (:from envelope))
        sender (if (sequential? sender) (first sender) sender)
        sender-email (:email sender)
        payload-rfc-id (mail/rfc-message-id payload)
        envelope-rfc-id (mail/rfc-message-id envelope)]
    (when-not (and (map? payload)
                   (nil? (:error payload))
                   (or payload-rfc-id envelope-rfc-id (:id payload) (:id envelope) (:message-id envelope))
                   (or (nil? (:id payload)) (nil? (:id envelope))
                       (= (:id payload) (:id envelope)))
                   (or (nil? payload-rfc-id) (nil? envelope-rfc-id)
                       (= payload-rfc-id envelope-rfc-id))
                   (string? sender-email)
                   (not (str/blank? sender-email)))
      (throw (ex-info "Invalid mail message payload" {:payload-type (type payload)})))
    payload))

(defn- remove-query-terms-option
  "Remove a blank query-terms value and its preceding option flag."
  [command]
  (let [arguments (vec command)
        placeholder-index (.indexOf arguments "{query-terms}")
        option-index (when (and (pos? placeholder-index)
                                (str/starts-with? (str (nth arguments (dec placeholder-index))) "-"))
                       (dec placeholder-index))]
    (if (neg? placeholder-index)
      arguments
      (vec (keep-indexed (fn [index argument]
                           (when-not (or (= index placeholder-index) (= index option-index))
                             argument))
                         arguments)))))

(defn- command-search!
  "Collect command envelopes across pages with bounded, visible coverage gaps."
  [descriptor timeout-ms search-query]
  (let [query-terms (->> (concat (when-let [lookback-days (:lookback-days search-query)]
                                   [(str "date:" lookback-days "d")])
                                 (:query-terms search-query))
                         (remove str/blank?)
                         (str/join " "))
        search-command (cond-> (:search-command descriptor)
                         (str/blank? query-terms) remove-query-terms-option)
        page-cursor-supported? (some #(str/includes? (str %) "{page}") search-command)
        max-envelopes (or (:max-envelopes search-query) (:max-envelopes descriptor) 500)
        max-pages (or (:max-pages search-query) (:max-pages descriptor) 100)
        resume-after-id (some-> (or (:resume-after-message-id search-query)
                                    (when-not (get-in descriptor [:incremental-cursor :page-complete?])
                                      (get-in descriptor [:incremental-cursor :incremental-continuation-message-id])))
                                str str/trim not-empty)
        resume-before-id (some-> (or (get-in descriptor [:incremental-cursor :incremental-last-message-id])
                                     (:resume-before-message-id search-query))
                                 str str/trim not-empty)
        initial-page (or (some-> (:page search-query) str str/trim not-empty)
                         (some-> (get-in descriptor [:incremental-cursor :next-page]) str str/trim not-empty)
                         "1")]
    (loop [page-token initial-page
           page-count 0
           seen-tokens #{initial-page}
           after-anchor-found? (nil? resume-after-id)
           before-anchor-found? (nil? resume-before-id)
           collected []
           errors []]
      (let [payload (try
                      (-> (command-json!
                           (expanded-command search-command
                                             {"{mailbox}" (:mailbox descriptor)
                                              "{query}" (json/write-str (dissoc search-query :resume-before-message-id :resume-after-message-id
                                                                                :incremental-cursors :page))
                                              "{query-terms}" query-terms
                                              "{sort}" (or (:sort-order search-query) "newest-first")
                                              "{page}" page-token})
                           timeout-ms)
                          (search-payload))
                      (catch Exception exception
                        {::search-error exception}))
            search-error-exception (::search-error payload)
            next-page (some-> (:next-page payload) str str/trim not-empty)
            next-page-count (inc page-count)
            after-result (if (and resume-after-id (not after-anchor-found?))
                           (backfill/envelopes-after-anchor (:envelopes payload) resume-after-id)
                           {:anchor-found? true :envelopes (vec (:envelopes payload))})
            next-after-found? (boolean (or after-anchor-found? (:anchor-found? after-result)))
            before-result (if resume-before-id
                            (backfill/envelopes-before-anchor (:envelopes after-result) resume-before-id)
                            {:anchor-found? true :envelopes (:envelopes after-result)})
            next-before-found? (boolean (or before-anchor-found? (:anchor-found? before-result)))
            incremental-anchor-found? (and resume-before-id (:anchor-found? before-result))
            remaining (- max-envelopes (count collected))
            page-envelopes (:envelopes before-result)
            pre-anchor-overflow? (and incremental-anchor-found? (> (count page-envelopes) remaining))
            collected-envelopes (into collected (take remaining page-envelopes))
            capped? (or pre-anchor-overflow?
                        (and (not incremental-anchor-found?)
                             (or (> (count page-envelopes) remaining)
                                 (and next-page (>= (count page-envelopes) remaining)))))
            missing-page-command? (and (not incremental-anchor-found?) next-page (not page-cursor-supported?))
            repeated-page? (and (not incremental-anchor-found?) next-page (contains? seen-tokens next-page))
            page-capped? (and (not incremental-anchor-found?) next-page (>= next-page-count max-pages))
            missing-anchor? (and (not search-error-exception)
                                 (or (nil? next-page) (and page-capped? (nil? resume-before-id)))
                                 (or (not next-after-found?) (not next-before-found?)))
            next-errors (cond-> errors
                          search-error-exception (conj (search-error descriptor search-error-exception))
                          missing-page-command? (conj {:provider (:id descriptor) :phase :search
                                                       :error "Provider pagination requires {page} in search-command"})
                          capped? (conj {:provider (:id descriptor) :phase :search
                                         :error (if resume-before-id
                                                  "incremental pagination cap reached"
                                                  "pagination cap reached")})
                          repeated-page? (conj {:provider (:id descriptor) :phase :search
                                                :error "Provider pagination cursor repeated"})
                          page-capped? (conj {:provider (:id descriptor) :phase :search
                                              :error "Provider pagination page cap reached"})
                          missing-anchor? (conj {:provider (:id descriptor) :phase :search
                                                 :error (if resume-before-id
                                                          "Incremental cursor not found within overlap"
                                                          "Backfill cursor not found")}))]
        (if (or search-error-exception incremental-anchor-found? (nil? next-page) capped?
                missing-page-command? repeated-page? page-capped?)
          {:envelopes collected-envelopes
           :errors next-errors
           :anchor-found? (if resume-after-id next-after-found? next-before-found?)
           :next-page (when (and (or capped? page-capped?) (not missing-anchor?))
                        (if (<= (count page-envelopes) remaining) next-page page-token))
           :page-complete? (when (and (or capped? page-capped?) (not missing-anchor?))
                             (<= (count page-envelopes) remaining))
           :history-exhausted? (and (not search-error-exception) (not missing-anchor?) (not capped?)
                                    (or incremental-anchor-found? (nil? next-page)))}
          (recur next-page next-page-count (conj seen-tokens next-page)
                 next-after-found? next-before-found? collected-envelopes next-errors))))))

(defn command-provider!
  "Build read-only provider functions from command argv templates."
  [{:keys [read-command] :as descriptor}]
  (let [timeout-ms (or (:timeout-ms descriptor) 120000)]
    (assoc descriptor
           :timeout-ms timeout-ms
           :search! (fn
                      ([search-query]
                       (command-search! descriptor timeout-ms search-query))
                      ([search-query incremental-cursor]
                       (command-search! (assoc descriptor :incremental-cursor incremental-cursor)
                                        timeout-ms search-query)))
           :read! (fn [envelope]
                    (-> (command-json!
                         (expanded-command read-command
                                           {"{mailbox}" (:mailbox descriptor)
                                            "{message-id}" (or (:id envelope) (mail/rfc-message-id envelope))})
                         timeout-ms)
                        (message-payload envelope))))))

(defn command-providers!
  "Build command-backed dependencies for every command descriptor."
  [provider-descriptors]
  (mapv command-provider! (filter #(= :command (:type %)) provider-descriptors)))
