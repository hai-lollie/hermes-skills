(ns unanswered-email-follow-up.plugin.cli
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [unanswered-email-follow-up.logic.backfill :as backfill]
            [unanswered-email-follow-up.logic.follow-up :as follow-up]
            [unanswered-email-follow-up.logic.mail :as mail-content]
            [unanswered-email-follow-up.logic.report :as report]
            [unanswered-email-follow-up.logic.schedule :as schedule]
            [unanswered-email-follow-up.plugin.config :as config]
            [unanswered-email-follow-up.plugin.follow-up-store :as store]
            [unanswered-email-follow-up.plugin.mail-reader :as mail-reader]
            [tick.core :as t])
  (:import [java.nio.file Files]
           [java.util UUID]))

(def ^:private default-mail-limits
  "Envelope and page budgets for one fetch when config.edn names none."
  {:max-envelopes 2000 :max-pages 100})

(def ^:private cap-gaps
  "Reader gaps that mean a budget ran out, which later runs resume from."
  #{:envelope-cap-reached :page-cap-reached})

(defn- runtime-options
  "Merge explicit exec overrides into the loaded runtime configuration."
  [settings options]
  (merge (select-keys settings [:messages-dir :state-file :unanswered-after-days :own-addresses
                                :backfill-file :backfill-chunk-size :incremental-overlap-days])
         {:report-max-age-days (get settings :report-max-age-days 365)
          :stuck-read-skip-after-runs (get settings :stuck-read-skip-after-runs 3)
          :skipped-read-expiry-days (get settings :skipped-read-expiry-days 30)}
         {:mail (merge default-mail-limits (:mail settings))
          :config (or (:config options) "config.edn")}
         (select-keys options [:messages-dir :at :report-id :provider-id :collection-id :errors :staged-file])))

(defn- current-instant!
  "Use the requested instant or read the current clock once."
  [options]
  (or (:at options) (str (t/instant))))

(defn- print-edn!
  "Print one machine-readable EDN value to standard output."
  [value]
  (println (pr-str value)))

(defn- collection-directory
  "Return the isolated staging directory for one collection generation."
  [options collection-id]
  (str (:messages-dir options) "/" collection-id))

(defn- sha256-hex
  "Return a stable opaque SHA-256 identifier for a deterministic text value."
  [value]
  (let [digest (java.security.MessageDigest/getInstance "SHA-256")
        bytes (.digest digest (.getBytes value java.nio.charset.StandardCharsets/UTF_8))]
    (apply str (map #(format "%02x" (bit-and % 0xff)) bytes))))

(defn- mailbox-fingerprint
  "Fingerprint the chosen descriptor keys, query terms, and normalized own addresses."
  [provider-config descriptor-keys]
  (sha256-hex
   (pr-str {:providers (mapv #(select-keys % descriptor-keys)
                             (sort-by (juxt #(str (:id %)) #(str (:mailbox %)) #(str (:type %)))
                                      (:providers provider-config)))
            :query-terms (vec (or (:query-terms provider-config) []))
            :own-addresses (->> (:own-addresses provider-config)
                                (map #(str/lower-case (str/trim %)))
                                distinct
                                sort
                                vec)})))

(defn provider-fingerprint
  "Fingerprint provider mailboxes, query terms, and normalized own addresses."
  [provider-config]
  (mailbox-fingerprint provider-config [:id :mailbox]))

(defn legacy-provider-fingerprint
  "Fingerprint the same mailboxes as the former command-provider descriptors did."
  [provider-config]
  (mailbox-fingerprint (update provider-config :providers
                               (partial mapv #(assoc % :type :command)))
                       [:id :mailbox :type]))

(defn- cursor-state!
  "Read stored cursors, adopting a legacy command-provider fingerprint once."
  [backfill-file provider-config]
  (backfill/adopt-legacy-fingerprint (store/read-state! backfill-file)
                                     (provider-fingerprint provider-config)
                                     (legacy-provider-fingerprint provider-config)))

(defn- expire-skips
  "Expire the skip records of the listed mailboxes; answer the cursors and expired counts."
  [cursor-state cursor-keys now expiry-days]
  (reduce (fn [[state expired] cursor-key]
            (if-let [cursor (get-in state [:cursors cursor-key])]
              (let [{next-cursor :cursor dropped :expired}
                    (backfill/expire-skipped-reads cursor now expiry-days)]
                [(assoc-in state [:cursors cursor-key] next-cursor) (assoc expired cursor-key dropped)])
              [state expired]))
          [cursor-state {}]
          cursor-keys))

(defn- coverage-of-configuration?
  "True for coverage of this configuration, or legacy coverage of its adopted collection."
  [{stored :provider-fingerprint collection-id :collection-id} provider-config cursor-state]
  (or (= stored (provider-fingerprint provider-config))
      (and (= stored (legacy-provider-fingerprint provider-config))
           (= collection-id (:collection-id cursor-state)))))

(defn- backfill-complete?
  "Return true when the current fingerprint has only completed page-capable mailboxes."
  [cursor-state provider-config]
  (let [provider-descriptors (:providers provider-config)
        fingerprint (provider-fingerprint provider-config)]
    (and (= fingerprint (:fingerprint cursor-state))
         (seq provider-descriptors)
         (every? :pageable? provider-descriptors)
         (every? (fn [{:keys [id mailbox]}]
                   (true? (get-in cursor-state [:cursors [id mailbox] :complete?])))
                 provider-descriptors))))

(defn- persistent-backfill-collection?
  "Return true when the current fingerprint owns the completed persistent history."
  [cursor-state provider-config collection-id]
  (and collection-id
       (= collection-id (:collection-id cursor-state))
       (backfill-complete? cursor-state provider-config)))

(defn- backfill-collection?
  "True when the collection is this configuration's persistent history, complete or not."
  [cursor-state provider-config collection-id]
  (boolean (and collection-id
                (= collection-id (:collection-id cursor-state))
                (= (provider-fingerprint provider-config) (:fingerprint cursor-state))
                (seq (:providers provider-config))
                (every? :pageable? (:providers provider-config)))))

(declare append-new-messages!)

(defn- validate-own-addresses!
  "Reject configurations without a nonblank own address."
  [options]
  (when (not-any? #(and (string? %) (not (str/blank? %)))
                  (:own-addresses options))
    (throw (ex-info "Configure own-addresses before fetching follow-up mail"
                    {:config (:config options)}))))

(defn- validate-provider-ids!
  "Require at least one configured provider and globally unique provider IDs."
  [options]
  (let [provider-ids (get-in options [:mail :providers])]
    (when (empty? provider-ids)
      (throw (ex-info "Configure at least one provider before fetching or scanning"
                      {:config (:config options)})))
    (doseq [[provider-id occurrences] (frequencies provider-ids)
            :when (< 1 occurrences)]
      (throw (ex-info "Duplicate provider ID"
                      {:provider-id provider-id :config (:config options)})))))

(defn- mail-configuration!
  "Resolve the configured mailboxes with the query terms and own addresses they cover."
  [options]
  (validate-provider-ids! options)
  (let [mailboxes (mail-reader/mail-providers! (:mail options))]
    {:mailboxes mailboxes
     :providers (mapv :descriptor mailboxes)
     :query-terms (vec (get-in options [:mail :query-terms]))
     :lookback-days (get-in options [:mail :lookback-days])
     :own-addresses (:own-addresses options)}))

(defn- present
  "The trimmed text of a stored value, or nil when it is blank."
  [value]
  (some-> value str str/trim not-empty))

(defn- search-terms
  "Query terms limited to the last days, when a day count applies."
  [days query-terms]
  (cond-> []
    days (conj (str "date:" days "d"))
    true (into query-terms)))

(defn- incremental-search
  "Resume a newest-first search from a mailbox's incremental cursor."
  [search cursor]
  (let [page-token (present (:next-page cursor))
        unfinished? (not (true? (:page-complete? cursor)))
        after-envelope (when unfinished? (present (:incremental-continuation-envelope-id cursor)))
        continuation (when (and unfinished? (not after-envelope))
                       (present (:incremental-continuation-message-id cursor)))
        last-read (present (:incremental-last-message-id cursor))]
    (cond-> (assoc search :stop-at-unreadable? true)
      page-token (assoc :page-token page-token)
      after-envelope (assoc :after-envelope-id after-envelope)
      continuation (assoc :after-message-id continuation)
      last-read (assoc :until-message-id last-read))))

(defn- rfc-anchorable?
  "True when a message has the RFC Message-ID and date a cursor anchor needs."
  [message]
  (boolean (and (present (:message-id message)) (:sent-at message))))

(defn- skipped-envelopes
  "The envelopes a reading skipped as undecodable, each with the page that listed it."
  [errors]
  (into [] (comp (filter #(= :envelope-unreadable (:gap %))) (map #(select-keys % [:envelope-id :page-token])))
        errors))

(defn- progress-errors
  "Errors that still block a cursor: a read that stopped after progress no longer does."
  [{:keys [stopped-at-unreadable? messages]} errors]
  (if (and stopped-at-unreadable? (seq messages))
    (filterv #(not= :message-unreadable (:gap %)) errors)
    errors))

(def ^:private retry-moved-error
  "The coverage error of a page-top retry whose failed message is no longer on its page."
  "Retried message moved; restarting at page one")

(def ^:private anonymous-stop-error
  "The coverage error of a page-top stop at a message that has neither ID."
  "Failed message has no ID; restarting at page one")

(defn- attempts
  "The message a reading stopped at and every message it attempted, in listing order."
  [{:keys [messages errors stopped-at-unreadable? stop-message-id anchor-reached? history-exhausted?
           skipped-reads]}]
  (let [stop-id (when stopped-at-unreadable?
                  (some #(when (= :message-unreadable (:gap %)) (:envelope-id %)) errors))
        stop-message-id (when (and stopped-at-unreadable? (nil? stop-id)) stop-message-id)
        skipped (fn [kind] (keep (fn [[skipped-kind id]] (when (= kind skipped-kind) id)) skipped-reads))]
    {:stopped? (true? stopped-at-unreadable?)
     :stop-id stop-id
     :stop-message-id stop-message-id
     :attempted-ids (cond-> (into (mapv :envelope-id messages) (skipped :envelope)) stop-id (conj stop-id))
     :attempted-message-ids (cond-> (into (mapv :message-id messages) (skipped :message))
                              stop-message-id (conj stop-message-id))
     :reached-end? (boolean (or anchor-reached? history-exhausted?))}))

(defn- retry-moved?
  "True when a cursor's page-top retry read on without its failed message."
  [cursor reading]
  (backfill/retry-missed? cursor (attempts reading)))

(defn- read-past-stuck!
  "Read a mailbox past deferred skips and every stop the stuck-read rule skips."
  [mailbox search own-addresses cursor limit]
  (let [first-reading (mail-reader/mailbox-mail! mailbox search own-addresses (set (:deferred-skips cursor)))]
    (if (retry-moved? cursor first-reading)
      first-reading
      (loop [search search
             latest first-reading
             reading first-reading]
        (let [stop (mail-content/counted-stop reading)
              skipped (set (:skipped-reads reading))]
          (if (and stop (not (skipped stop)) (backfill/skip-stuck-read? cursor stop limit))
            (if-let [continuation-search (mail-content/continuation-search search latest)]
              (let [continuation (mail-reader/mailbox-mail! mailbox continuation-search own-addresses
                                                            (conj skipped stop))]
                (recur continuation-search continuation (mail-content/skip-past reading continuation)))
              (mail-content/defer-skip reading))
            reading))))))

(defn- track-stuck-reads
  "Count where a reading stuck, unless its retry moved, and time the reads it skipped."
  [next-cursor cursor reading moved? at]
  (backfill/track-stuck-reads next-cursor cursor {:stop (when-not moved? (mail-content/counted-stop reading))
                                                  :skipped (:skipped-reads reading)
                                                  :read-identities (:read-identities reading)
                                                  :deferred (:deferred-reads reading)
                                                  :at at}))

(defn- anonymous-stop?
  "True when a reading stopped atop a later page at a message it cannot name nor defer."
  [reading]
  (and (empty? (:deferred-reads reading))
       (backfill/anonymous-page-top-stop? (attempts reading) (:resume reading))))

(defn- remember-stop
  "Record where a reading stopped, or forget it once a run read on or the pass restarted."
  [cursor reading restarted?]
  (let [{:keys [stop-id stop-message-id attempted-ids]} (attempts reading)]
    (backfill/record-stop cursor {:stopped-envelope-id (when-not restarted? stop-id)
                                  :stopped-message-id (when-not restarted? stop-message-id)
                                  :attempted? (boolean (or restarted? (seq attempted-ids)))})))

(defn- incremental-checkpoint
  "Advance one mailbox's incremental cursor, restarting a refused or lost position."
  [cursor {:keys [messages errors resume stopped-at-unreadable? retry-moved? anonymous-stop? checkpoint-gone?]
           :as reading}
   fetched-at]
  (let [restart? (or (and (present (:next-page cursor)) (some :page-token-rejected? errors))
                     (some #(= :resume-anchor-missing (:gap %)) errors)
                     retry-moved?
                     anonymous-stop?)
        start (if restart? (backfill/restart-incremental-pass cursor) cursor)
        blocking (cond->> (cond-> (progress-errors reading errors)
                            retry-moved? (conj {:error retry-moved-error})
                            anonymous-stop? (conj {:error anonymous-stop-error}))
                   checkpoint-gone? (filterv #(not= :stop-anchor-missing (:gap %))))]
    (-> (backfill/advance-incremental start messages blocking fetched-at
                                      {:next-page (:page-token resume)
                                       :page-complete? (:page-complete? resume)
                                       :after-envelope-id (:after-envelope-id resume)
                                       :stopped? (true? stopped-at-unreadable?)})
        (remember-stop reading (boolean restart?))
        (backfill/record-skipped-envelopes cursor (:skipped reading) (map :envelope-id messages)
                                           {:pass :incremental})
        (track-stuck-reads cursor reading (true? retry-moved?) fetched-at))))

(defn- fetch-mail!
  "Stage a fresh collection with durable coverage and generation identity."
  [options]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (validate-own-addresses! options)
      (let [provider-config (mail-configuration! options)
            stored-state (when (:backfill-file options)
                           (cursor-state! (:backfill-file options) provider-config))
            persistent? (persistent-backfill-collection? stored-state provider-config
                                                         (:collection-id stored-state))
            fetched-at (current-instant! options)
            cursor-keys (mapv (juxt :id :mailbox) (:providers provider-config))
            [cursor-state expired] (if persistent?
                                     (expire-skips stored-state cursor-keys fetched-at
                                                   (:skipped-read-expiry-days options))
                                     [stored-state {}])
            collection-id (if persistent? (:collection-id cursor-state) (str (UUID/randomUUID)))
            days (if persistent?
                   (or (:incremental-overlap-days options) (:lookback-days provider-config))
                   (:lookback-days provider-config))
            search (merge (select-keys (:mail options) [:max-envelopes :max-pages])
                          {:query-terms (search-terms days (:query-terms provider-config))
                           :sort :newest-first})
            readings (into []
                           (comp (remove #(= :mcp (get-in % [:descriptor :type])))
                                 (map (fn [{:keys [descriptor] :as mailbox}]
                                        (let [cursor-key [(:id descriptor) (:mailbox descriptor)]
                                              cursor (get-in cursor-state [:cursors cursor-key])
                                              checkpoint-date (present (:incremental-last-sent-at cursor))
                                              window (when days
                                                       (backfill/incremental-window-days days checkpoint-date
                                                                                         fetched-at))
                                              reading (if persistent?
                                                        (read-past-stuck!
                                                         mailbox
                                                         (-> search
                                                             (assoc :query-terms
                                                                    (search-terms window (:query-terms provider-config)))
                                                             (incremental-search cursor))
                                                         (:own-addresses provider-config)
                                                         cursor
                                                         (:stuck-read-skip-after-runs options))
                                                        (mail-reader/mailbox-mail! mailbox search
                                                                                   (:own-addresses provider-config)))
                                              split (mail-content/coverage-notes (:errors reading))
                                              moved? (boolean (and persistent?
                                                                   (retry-moved? cursor (merge reading split))))
                                              anonymous? (boolean (and persistent?
                                                                       (anonymous-stop? (merge reading split))))
                                              checkpoint-gone? (boolean
                                                                (and persistent? checkpoint-date
                                                                     (some #(= :stop-anchor-missing (:gap %))
                                                                           (:errors split))))
                                              stop-split (if (:stopped-at-unreadable? reading)
                                                           (mail-content/stopped-read-coverage (:errors split))
                                                           {:errors (:errors split) :notes []})
                                              gone-split (cond-> (if checkpoint-gone?
                                                                   (mail-content/checkpoint-gone-coverage
                                                                    (:errors stop-split))
                                                                   {:errors (:errors stop-split) :notes []})
                                                           (:stopped-at-unreadable? reading) (assoc :notes []))
                                              reported {:errors (cond-> (:errors gone-split)
                                                                  moved? (conj {:provider (:id descriptor)
                                                                                :error retry-moved-error})
                                                                  anonymous? (conj {:provider (:id descriptor)
                                                                                    :error anonymous-stop-error}))
                                                        :notes (into (:notes stop-split) (:notes gone-split))}]
                                          (merge reading
                                                 split
                                                 {:cursor-key cursor-key
                                                  :retry-moved? moved?
                                                  :anonymous-stop? anonymous?
                                                  :checkpoint-gone? checkpoint-gone?
                                                  :reported-errors (:errors reported)
                                                  :stop-notes (:notes reported)
                                                  :skipped (skipped-envelopes (:errors reading))})))))
                           (:mailboxes provider-config))
            messages (vec (mapcat :messages readings))
            next-cursor-state (when persistent?
                                (let [readings-by-key (into {} (map (juxt :cursor-key identity)) readings)]
                                  (update cursor-state :cursors
                                          (fn [cursors]
                                            (into {}
                                                  (map (fn [[cursor-key cursor]]
                                                         [cursor-key
                                                          (if-let [reading (readings-by-key cursor-key)]
                                                            (incremental-checkpoint cursor reading fetched-at)
                                                            cursor)]))
                                                  cursors)))))
            notes (into (if persistent?
                          (into (backfill/skipped-envelope-notes (:cursors next-cursor-state) cursor-keys)
                                (mail-content/expired-skip-notes expired cursor-keys))
                          (vec (mapcat :notes readings)))
                        (mapcat :stop-notes)
                        readings)
            mcp-providers (into [] (comp (filter #(= :mcp (:type %))) (map :id)) (:providers provider-config))
            coverage-errors (vec (concat (mapcat :reported-errors readings)
                                         (map (fn [provider-id]
                                                {:provider provider-id
                                                 :error "MCP mail awaiting staging"})
                                              mcp-providers)))
            messages-written (volatile! nil)
            staging-errors (if (seq coverage-errors)
                             coverage-errors
                             [{:provider :collection :error "Collection staging in progress"}])]
        (store/save-state! (:state-file options)
                           (assoc (store/read-state! (:state-file options))
                                  :coverage {:complete? false :errors staging-errors
                                             :pending-providers mcp-providers
                                             :provider-fingerprint (provider-fingerprint provider-config)
                                             :collection-id collection-id :consumed? false
                                             :fetched-at fetched-at}))
        (if persistent?
          (vreset! messages-written (append-new-messages! options collection-id messages))
          (do
            (store/write-messages! (collection-directory options collection-id) messages)
            (vreset! messages-written (count messages))))
        (when-not persistent?
          (store/reclaim-collections! (:messages-dir options) collection-id false))
        (store/save-state! (:state-file options)
                           (assoc (store/read-state! (:state-file options))
                                  :coverage {:complete? (and (empty? coverage-errors)
                                                             (empty? (mail-content/blocking-notes notes)))
                                             :errors coverage-errors
                                             :notes notes
                                             :pending-providers mcp-providers
                                             :provider-fingerprint (provider-fingerprint provider-config)
                                             :collection-id collection-id :consumed? false
                                             :fetched-at fetched-at}))
        (when persistent?
          (store/save-state! (:backfill-file options) next-cursor-state))
        (print-edn! {:messages-written @messages-written
                     :errors (mapv #(select-keys % [:provider :error]) coverage-errors)
                     :notes notes
                     :mcp-providers mcp-providers
                     :collection-id collection-id})))))

(defn- message-identity
  "Identify one normalized message within its provider and mailbox."
  [message]
  (if (and (string? (:message-id message)) (not (str/blank? (:message-id message))))
    [:rfc (name (:provider message)) (:mailbox message) (:message-id message)]
    [(name (:provider message)) (:mailbox message)
     (:envelope-id message) (:message-id message)
     (:thread-id message) (:sent-at message) (:subject message)]))

(defn- new-message-batch
  "Keep messages absent from a running identity set, including earlier batch entries."
  [existing-identities messages]
  (second
   (reduce (fn [[seen accepted] message]
             (let [identity (message-identity message)]
               (if (contains? seen identity)
                 [seen accepted]
                 [(conj seen identity) (conj accepted message)])))
           [existing-identities []]
           messages)))

(defn- append-new-messages!
  "Append only messages not already present in a backfill collection."
  [options collection-id messages]
  (let [directory (collection-directory options collection-id)
        existing (set (map message-identity (store/read-messages! directory)))
        new-messages (new-message-batch existing messages)]
    (store/append-messages! directory new-messages)
    (count new-messages)))

(defn- backfill-search
  "Build one bounded oldest-first search from a mailbox's backfill cursor."
  [options provider-config cursor]
  (let [page-token (present (:next-page cursor))
        resume-envelope (present (:resume-envelope-id cursor))
        anchor (when-not (or resume-envelope (and page-token (true? (:page-complete? cursor))))
                 (present (:last-message-id cursor)))]
    (cond-> {:query-terms (:query-terms provider-config)
             :sort :oldest-first
             :max-envelopes (or (:backfill-chunk-size options) 1000)
             :max-pages (get-in options [:mail :max-pages])
             :stop-at-unreadable? true}
      page-token (assoc :page-token page-token)
      resume-envelope (assoc :after-envelope-id resume-envelope)
      anchor (assoc :after-message-id anchor))))

(defn- provider-backfill!
  "Stage one mailbox chunk and advance only when every read succeeds."
  [options provider-config collection-id {:keys [descriptor] :as mailbox}]
  (let [provider-id (:id descriptor)
        cursor-key [provider-id (:mailbox descriptor)]
        cursor (get-in options [:cursor-state :cursors cursor-key]
                       (backfill/initial-cursor))]
    (if (:complete? cursor)
      {:cursor-key cursor-key :cursor cursor :messages-staged 0 :errors []}
      (let [collected (read-past-stuck! mailbox
                                        (backfill-search options provider-config cursor)
                                        (:own-addresses provider-config)
                                        cursor
                                        (:stuck-read-skip-after-runs options))
            blocking (:errors (mail-content/coverage-notes (:errors collected)))
            capped? (some #(cap-gaps (:gap %)) blocking)
            anchor-gap? #(= :resume-anchor-missing (:gap %))
            empty-end? (and (present (:next-page cursor))
                            (:history-exhausted? collected)
                            (empty? (:messages collected))
                            (every? anchor-gap? blocking))
            empty-end-restart (when empty-end? (backfill/restart-after-empty-end cursor))
            unexpected-errors (vec (remove #(or (cap-gaps (:gap %)) (and empty-end? (anchor-gap? %)))
                                           blocking))
            anchor-present? (some rfc-anchorable? (:messages collected))
            token-rejected? (and (present (:next-page cursor))
                                 (some :page-token-rejected? unexpected-errors))
            anchor-lost? (some anchor-gap? unexpected-errors)
            moved? (retry-moved? cursor collected)
            anonymous? (anonymous-stop? collected)
            blank-page-token? (and (contains? cursor :next-page)
                                   (nil? (present (:next-page cursor))))
            restarting? (boolean (or empty-end-restart token-rejected? anchor-lost? moved? anonymous?))
            cursor-for-advance (cond
                                 empty-end-restart empty-end-restart
                                 (or token-rejected? anchor-lost? moved? anonymous?) (backfill/restart-backfill cursor)
                                 blank-page-token? (dissoc cursor :next-page :page-complete?)
                                 :else cursor)
            zero-after-filter? (and capped?
                                    (empty? (:messages collected))
                                    (present (get-in collected [:resume :page-token])))
            coverage-errors (cond-> unexpected-errors
                              empty-end-restart
                              (conj {:provider provider-id
                                     :error "Backfill page token past the end; restarting at page one once"})
                              token-rejected?
                              (conj {:provider provider-id
                                     :error "Provider page token failed; falling back to page one"})
                              anchor-lost?
                              (conj {:provider provider-id
                                     :error "Backfill anchor missing; restarting at page one"})
                              moved?
                              (conj {:provider provider-id :error retry-moved-error})
                              anonymous?
                              (conj {:provider provider-id :error anonymous-stop-error})
                              blank-page-token?
                              (conj {:provider provider-id
                                     :error "Blank provider page token; recovered at page one"})
                              (and capped? (not anchor-present?) (not zero-after-filter?))
                              (conj {:provider provider-id
                                     :error "Backfill capped chunk cannot advance RFC anchor"}))
            staged (append-new-messages! options collection-id (:messages collected))
            next-cursor (-> (backfill/advance-cursor
                             cursor-for-advance (:messages collected)
                             {:history-exhausted? (:history-exhausted? collected)
                              :next-page (get-in collected [:resume :page-token])
                              :page-complete? (get-in collected [:resume :page-complete?])
                              :resume-envelope-id (when (:stopped-at-unreadable? collected)
                                                    (get-in collected [:resume :after-envelope-id]))
                              :errors (progress-errors collected coverage-errors)
                              :updated-at (current-instant! options)})
                            (remember-stop collected restarting?)
                            (backfill/record-skipped-envelopes cursor
                                                               (skipped-envelopes (:errors collected))
                                                               (map :envelope-id (:messages collected))
                                                               {:pass :backfill
                                                                :restarting? restarting?})
                            (track-stuck-reads cursor collected moved? (current-instant! options)))]
        (merge {:cursor-key cursor-key
                :cursor next-cursor
                :messages-staged staged
                :advanced? (backfill/advanced? cursor next-cursor)}
               (if (:stopped-at-unreadable? collected)
                 (mail-content/stopped-read-coverage coverage-errors)
                 {:errors coverage-errors :notes []}))))))

(defn- backfill-mail!
  "Process bounded mailbox chunks and atomically persist cursor coverage."
  [options]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (store/with-state-lock!
        (:backfill-file options)
        (fn []
          (validate-own-addresses! options)
          (let [provider-config (mail-configuration! options)
                fingerprint (provider-fingerprint provider-config)
                cursor-keys (mapv (juxt :id :mailbox) (:providers provider-config))
                [cursor-state expired]
                (expire-skips (let [stored-state (cursor-state! (:backfill-file options) provider-config)]
                                (if (= fingerprint (:fingerprint stored-state))
                                  stored-state
                                  {:version 1 :fingerprint fingerprint
                                   :collection-id (str "backfill-" fingerprint)
                                   :cursors {}}))
                              cursor-keys
                              (current-instant! options)
                              (:skipped-read-expiry-days options))
                collection-id (or (:collection-id cursor-state) (str "backfill-" fingerprint))
                worker-options (assoc options :cursor-state cursor-state)]
            (when-not (every? :pageable? (:providers provider-config))
              (throw (ex-info "Backfill requires page-capable providers; MCP providers use fetch and stage"
                              {:config (:config options)})))
            (let [results (mapv #(provider-backfill! worker-options provider-config collection-id %)
                                (:mailboxes provider-config))
                  cursors (into {} (map (juxt :cursor-key :cursor) results))
                  next-cursor-state (assoc cursor-state
                                           :version 1
                                           :collection-id collection-id
                                           :cursors (merge (:cursors cursor-state) cursors))
                  unexpected-errors (vec (mapcat :errors results))
                  notes (-> (backfill/skipped-envelope-notes (:cursors next-cursor-state) cursor-keys)
                            (into (mail-content/expired-skip-notes expired cursor-keys))
                            (into (mapcat :notes) results))
                  backfill-done? (backfill-complete? next-cursor-state provider-config)
                  complete? (and backfill-done? (empty? unexpected-errors)
                                 (empty? (mail-content/blocking-notes notes)))
                  progress (mapv (fn [{:keys [id mailbox]}]
                                   (let [cursor (get-in next-cursor-state [:cursors [id mailbox]])]
                                     {:provider id
                                      :processed-count (:processed-count cursor 0)
                                      :complete? (true? (:complete? cursor))}))
                                 (:providers provider-config))
                  fetched-at (current-instant! options)
                  coverage (cond-> {:complete? complete?
                                    :errors unexpected-errors
                                    :notes notes
                                    :pending-providers []
                                    :provider-fingerprint fingerprint
                                    :collection-id collection-id
                                    :consumed? false
                                    :fetched-at fetched-at}
                             (not backfill-done?) (assoc :backfill progress))]
              (store/save-state! (:backfill-file options) next-cursor-state)
              (store/save-state! (:state-file options)
                                 (assoc (store/read-state! (:state-file options)) :coverage coverage))
              (print-edn! {:collection-id collection-id
                           :messages-staged (reduce + 0 (map :messages-staged results))
                           :complete? complete?
                           :errors (mapv #(select-keys % [:provider :error]) unexpected-errors)
                           :notes notes
                           :backfill progress
                           :providers (mapv (fn [{:keys [cursor-key cursor messages-staged advanced?]}]
                                              {:provider (first cursor-key)
                                               :complete? (:complete? cursor)
                                               :advanced? (boolean advanced?)
                                               :messages-staged messages-staged})
                                            results)}))))))))

(defn- opaque-cursor-id
  "Derive an opaque stable identifier from a provider and mailbox cursor key."
  [cursor-key]
  (sha256-hex (pr-str cursor-key)))

(defn- backfill-status!
  "Print backfill progress with opaque cursor IDs and no provider identities."
  [options]
  (store/with-state-lock!
    (:backfill-file options)
    (fn []
      (let [cursor-state (store/read-state! (:backfill-file options))]
        (print-edn!
         {:version 1
          :cursors (into {}
                         (map (fn [[cursor-key cursor]]
                                [(opaque-cursor-id cursor-key)
                                 (cond-> (select-keys cursor [:phase :complete? :processed-count
                                                              :last-sent-at :updated-at
                                                              :incremental-last-sent-at :incremental-updated-at])
                                   (pos? (backfill/skipped-envelope-count cursor))
                                   (assoc :skipped-envelope-count (backfill/skipped-envelope-count cursor))
                                   (pos? (backfill/skipped-read-count cursor))
                                   (assoc :skipped-read-count (backfill/skipped-read-count cursor)))]))
                         (:cursors cursor-state))})))))

(defn- scan-mail!
  "Scan only a fresh generation and persist consumption before cleanup."
  [options locales]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (let [provider-config (mail-configuration! options)
            previous-state (store/read-state! (:state-file options))
            coverage (:coverage previous-state)
            collection-id (:collection-id coverage)
            directory (when collection-id (collection-directory options collection-id))
            messages (if directory (store/read-messages! directory) [])
            cursor-state (when (:backfill-file options)
                           (cursor-state! (:backfill-file options) provider-config))
            persistent? (backfill-collection? cursor-state provider-config collection-id)
            fresh? (and collection-id (false? (:consumed? coverage)))
            effective-state (if fresh?
                              previous-state
                              (assoc previous-state :coverage
                                     (assoc coverage :complete? false :consumed? true
                                            :errors [{:provider :collection
                                                      :error "No fresh collection"}])))
            candidates (if fresh?
                         (follow-up/candidates locales messages (current-instant! options)
                                               (select-keys options [:unanswered-after-days]))
                         [])
            state (report/record-follow-ups effective-state candidates (current-instant! options)
                                            {:read-evidence (when fresh? (follow-up/read-evidence messages))})
            consumed-state (if persistent? state (assoc-in state [:coverage :consumed?] true))
            coverage-fingerprint (:provider-fingerprint coverage)]
        (when (and (:backfill-file options) coverage-fingerprint
                   (not (coverage-of-configuration? coverage provider-config cursor-state)))
          (throw (ex-info "Provider configuration changed; fetch a new collection before scan"
                          {:collection-id collection-id})))
        (store/save-state! (:state-file options) consumed-state)
        (when-not persistent?
          (store/reclaim-collections! (:messages-dir options) collection-id
                                      (true? (get-in consumed-state [:coverage :consumed?]))))
        (print-edn! {:messages-read (count messages)
                     :candidates (count candidates)
                     :pending (count (:pending consumed-state))
                     :fresh-collection (boolean fresh?)})))))

(defn- report-recency!
  "The clock instant and configured maximum age that decide which candidates a report shows."
  [options]
  {:now (current-instant! options) :max-age-days (:report-max-age-days options)})

(defn- pending!
  "Print the current follow-up report from durable state."
  [options]
  (print-edn! (report/public-report
               (:pending (store/read-state! (:state-file options)))
               (report-recency! options))))

(defn- deliver-report!
  "Print the pending report without acknowledging transport delivery."
  [options]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (let [pending (:pending (store/read-state! (:state-file options)))]
        (when (seq pending)
          (print-edn! (report/public-report pending (report-recency! options))))))))

(defn- acknowledge-report!
  "Clear a report only after explicit transport acknowledgement."
  [options]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (let [state (store/read-state! (:state-file options))
            pending-report (get-in state [:pending :follow-up])]
        (when pending-report
          (store/save-state! (:state-file options)
                             (report/acknowledge-report state (:report-id options)
                                                        (current-instant! options))))
        (print-edn! {:acknowledged (boolean pending-report)})))))

(defn- stage-mail!
  "Read one staged MCP provider into the current collection and record its coverage."
  [options]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (let [state (store/read-state! (:state-file options))
            coverage (:coverage state)
            provider-id (:provider-id options)
            descriptor (some #(when (= provider-id (:id %)) %)
                             (:providers (mail-configuration! options)))]
        (when (or (not= (:collection-id options) (:collection-id coverage))
                  (:consumed? coverage))
          (throw (ex-info "Collection generation is stale or already consumed"
                          {:collection-id (:collection-id options)})))
        (when-not descriptor
          (throw (ex-info "Unknown MCP provider" {:provider-id provider-id})))
        (when-not (= :mcp (:type descriptor))
          (throw (ex-info "MCP staging requires :type :mcp" {:provider-id provider-id})))
        (when-not (some #{provider-id} (:pending-providers coverage))
          (throw (ex-info "Provider is not pending coverage acknowledgement"
                          {:provider-id provider-id})))
        (let [staged (mail-reader/staged-mail! (:mail options) provider-id (:staged-file options)
                                               (:own-addresses options))
              directory (collection-directory options (:collection-id coverage))
              existing-identities (set (map message-identity (store/read-messages! directory)))
              new-messages (new-message-batch existing-identities (:messages staged))
              unread? (and (empty? (:messages staged))
                           (some #(= :search-failed (:gap %)) (:errors staged)))
              remaining-pending (if unread?
                                  (:pending-providers coverage)
                                  (vec (remove #{provider-id} (:pending-providers coverage))))
              errors (vec (concat (remove #(= provider-id (:provider %)) (:errors coverage))
                                  (:errors staged)))]
          (store/append-messages! directory new-messages)
          (store/save-state! (:state-file options)
                             (assoc state :coverage
                                    (assoc coverage
                                           :complete? (and (empty? remaining-pending) (empty? errors)
                                                           (empty? (:notes coverage)))
                                           :errors errors
                                           :pending-providers remaining-pending
                                           :fetched-at (current-instant! options))))
          (print-edn! {:messages-staged (count new-messages)
                       :collection-id (:collection-id coverage)
                       :errors (count (:errors staged))}))))))

(defn- delete-staged-file!
  "Delete the staged MCP file if it is still on disk."
  [staged-file]
  (Files/deleteIfExists (.toPath (io/file (str staged-file)))))

(defn- staged-file-kept!
  "Delete the staged MCP file, answering the failure when it stays on disk."
  [staged-file]
  (try
    (delete-staged-file! staged-file)
    nil
    (catch java.io.IOException failure
      failure)))

(defn- kept-staged-file-failure
  "The failure reporting a kept staged file, caused by the command's own failure if any."
  [command-failure kept]
  (let [failure (ex-info "Staged mail file kept after the command" {:staged-file-kept true}
                         (or command-failure kept))]
    (when command-failure
      (.addSuppressed failure kept))
    failure))

(defn- with-staged-file-cleanup!
  "Run a command, then delete the staged MCP file it was given, even after a failure."
  [{:keys [staged-file]} command!]
  (let [outcome (try
                  {:value (command!)}
                  (catch Exception failure
                    {:failure failure}))
        kept (when staged-file (staged-file-kept! staged-file))]
    (when (or kept (:failure outcome))
      (throw (if kept
               (kept-staged-file-failure (:failure outcome) kept)
               (:failure outcome))))
    (:value outcome)))

(defn- record-coverage!
  "Resolve current-generation MCP coverage with sanitized errors."
  [options]
  (store/with-state-lock!
    (:state-file options)
    (fn []
      (let [state (store/read-state! (:state-file options))
            coverage (:coverage state)
            provider-id (:provider-id options)
            pending-providers (:pending-providers coverage)]
        (when (or (not= (:collection-id options) (:collection-id coverage))
                  (:consumed? coverage))
          (throw (ex-info "Collection generation is stale or already consumed"
                          {:provider-id provider-id})))
        (when-not (some #{provider-id} pending-providers)
          (throw (ex-info "Provider is not pending coverage acknowledgement"
                          {:provider-id provider-id})))
        (let [remaining-pending (vec (remove #{provider-id} pending-providers))
              reported-errors (mapv (fn [provider-error]
                                      {:provider provider-id
                                       :error (mail-content/redact-private-text (:error provider-error))})
                                    (:errors options))
              errors (vec (concat (remove #(= provider-id (:provider %)) (:errors coverage))
                                  reported-errors))
              next-coverage {:complete? (and (empty? remaining-pending) (empty? errors)
                                             (empty? (:notes coverage)))
                             :errors errors
                             :notes (vec (:notes coverage))
                             :pending-providers remaining-pending
                             :provider-fingerprint (:provider-fingerprint coverage)
                             :collection-id (:collection-id coverage)
                             :consumed? false
                             :fetched-at (current-instant! options)}]
          (store/save-state! (:state-file options) (assoc state :coverage next-coverage))
          (print-edn! {:provider provider-id :complete? (:complete? next-coverage)
                       :errors (count errors)}))))))

(defn- schedules!
  "Print cron schedules from the schedule nested in config.edn."
  [settings]
  (print-edn! (schedule/cron-schedules (:schedule settings))))

(defn- run-command!
  "Load config and locales, then execute one follow-up command."
  [{:keys [command] :as options}]
  (let [settings (config/load-config! (or (:config options) "config.edn"))
        locales (config/load-locales! settings)
        runtime (runtime-options settings options)]
    (case command
      :schedules (schedules! settings)
      :backfill (backfill-mail! runtime)
      :backfill-status (backfill-status! runtime)
      :stage (if (:staged-file runtime)
               (stage-mail! runtime)
               (throw (ex-info "Staging requires :staged-file" {:provider-id (:provider-id runtime)})))
      :fetch (let [provider-config (mail-configuration! runtime)]
               (if (and (:backfill-file runtime)
                        (every? :pageable? (:providers provider-config))
                        (not (backfill-complete? (cursor-state! (:backfill-file runtime) provider-config)
                                                 provider-config)))
                 (backfill-mail! runtime)
                 (fetch-mail! runtime)))
      :record-coverage (record-coverage! runtime)
      :scan (scan-mail! runtime locales)
      :pending (pending! runtime)
      :deliver (deliver-report! runtime)
      :ack (acknowledge-report! runtime)
      (throw (ex-info "Unknown command. Use schedules, backfill, backfill-status, stage, fetch, record-coverage, scan, pending, deliver or ack."
                      {:command command})))))

(defn main!
  "Execute one follow-up command; :stage also owns and deletes its staged MCP file."
  [{:keys [command] :as options}]
  (if (= :stage command)
    (with-staged-file-cleanup! options #(run-command! options))
    (run-command! options)))
