(ns unanswered-email-follow-up.mail-reader-test
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is use-fixtures]]
            [unanswered-email-follow-up.mail-fixture :as fixture]
            [unanswered-email-follow-up.plugin.mail-reader :as mail-reader])
  (:import [java.nio.file Files]
           [java.nio.file.attribute PosixFilePermissions]))

(use-fixtures :each fixture/delete-workspaces)

(defn- page-json
  "A synthetic search payload naming the envelopes and the next page."
  [ids next-page]
  (json/write-str (cond-> {:envelopes (mapv (fn [id] {:id id :messageId (str "<" id "@example.invalid>")}) ids)}
                    next-page (assoc :nextPage next-page))))

(def ^:private read-command
  ["bb" "-e"
   (str "(require '[clojure.data.json :as json]) (let [id (first *command-line-args*)] "
        "(when (= id \"broken\") (throw (ex-info \"read failed for friend@example.invalid\" {}))) "
        "(println (json/write-str {:id id :messageId (str \"<\" id \"@example.invalid>\") "
        ":date \"2026-12-01T00:00:00Z\" :subject \"Question\" :text \"Could you answer?\" "
        ":from {:email (if (= id \"mine\") \"owner@example.invalid\" \"friend@example.invalid\")}})))")
   "{message-id}"])

(defn- reader-mail
  "Mail settings naming the synthetic reader providers written for one test."
  [reader-providers]
  (let [workspace (fixture/workspace! "follow-up-mail-reader-test")]
    {:reader-config (fixture/reader-config! (str workspace "/config.edn") reader-providers)
     :providers (vec (keys reader-providers))}))

(deftest configured-providers-resolve-with-their-page-capability-test
  (let [mail (reader-mail {:paged {:type :command :mailbox "All Mail"
                                   :search-command ["mail-search" "{page}"] :read-command ["mail-read"]}
                           :single-page {:type :command :mailbox "Archive"
                                         :search-command ["mail-search"] :read-command ["mail-read"]}
                           :assistant {:type :mcp :mailbox "All Mail"}})]
    (is (= {:paged {:id :paged :type :command :mailbox "All Mail" :pageable? true}
            :single-page {:id :single-page :type :command :mailbox "Archive" :pageable? false}
            :assistant {:id :assistant :type :mcp :mailbox "All Mail" :pageable? false}}
           (into {} (map (fn [{:keys [descriptor]}]
                           [(:id descriptor) (select-keys descriptor [:id :type :mailbox :pageable?])]))
                 (mail-reader/mail-providers! mail))))
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Mail provider is not configured"
                          (mail-reader/mail-providers! (assoc mail :providers [:missing]))))))

(deftest mailbox-mail-reads-follow-up-messages-and-reports-gaps-as-errors-test
  (let [mail (reader-mail {:archive {:type :command :mailbox "All Mail"
                                     :search-command ["bb" "-e"
                                                      (str "(println (if (= \"2\" (first *command-line-args*)) "
                                                           (pr-str (page-json ["broken" "later"] nil)) " "
                                                           (pr-str (page-json ["mine" "theirs"] "2")) "))")
                                                      "{page}"]
                                     :read-command read-command}})
        [mailbox] (mail-reader/mail-providers! mail)
        collected (mail-reader/mailbox-mail! mailbox {:query-terms [] :sort :oldest-first
                                                      :max-envelopes 3 :max-pages 5}
                                             ["owner@example.invalid"])]
    (is (= [["<mine@example.invalid>" :outgoing] ["<theirs@example.invalid>" :incoming]]
           (mapv (juxt :message-id :direction) (:messages collected))))
    (is (= "Could you answer?" (:body (second (:messages collected)))))
    (is (= [{:provider :archive :phase :search :gap :envelope-cap-reached :error "pagination cap reached"}
            {:provider :archive :phase :read :gap :message-unreadable :envelope-id "broken"
             :error "Mail command failed"}]
           (:errors collected)))
    (is (= {:page-token "2" :page-complete? false :after-envelope-id "broken"
            :after-message-id "<broken@example.invalid>"}
           (:resume collected)))
    (is (false? (:history-exhausted? collected)))))

(deftest mailbox-mail-stops-before-the-last-processed-message-test
  (let [mail (reader-mail {:archive {:type :command :mailbox "All Mail"
                                     :search-command ["bb" "-e" (str "(println " (pr-str (page-json ["new" "seen" "older"] nil)) ")")
                                                      "{page}"]
                                     :read-command read-command}})
        [mailbox] (mail-reader/mail-providers! mail)
        collected (mail-reader/mailbox-mail! mailbox {:query-terms ["date:30d"] :sort :newest-first
                                                      :max-envelopes 10 :max-pages 5
                                                      :until-message-id "<seen@example.invalid>"}
                                             ["owner@example.invalid"])]
    (is (= ["<new@example.invalid>"] (mapv :message-id (:messages collected))))
    (is (= [] (:errors collected)))
    (is (true? (:anchor-reached? collected)))))

(defn- archive-mailbox!
  "Resolve a one-page command mailbox listing the given envelopes."
  [envelopes]
  (let [listing (pr-str (json/write-str {:envelopes envelopes}))]
    (first (mail-reader/mail-providers!
            (reader-mail {:archive {:type :command :mailbox "All Mail"
                                    :search-command ["bb" "-e" (str "(println " listing ")") "{page}"]
                                    :read-command read-command}})))))

(deftest only-messages-that-were-read-count-as-read-test
  (let [collected (mail-reader/mailbox-mail! (archive-mailbox! [{:id "theirs"} {:id "broken"} {:id "mine"}])
                                             {:query-terms [] :sort :newest-first :max-envelopes 10 :max-pages 5}
                                             ["owner@example.invalid"])]
    (is (= [[:envelope "theirs"] [:envelope "mine"]] (:read-identities collected)))))

(deftest a-skipped-message-is-reported-only-when-it-was-listed-test
  (let [collected (mail-reader/mailbox-mail! (archive-mailbox! [{:id "theirs"} {:id "broken"}])
                                             {:query-terms [] :sort :newest-first :max-envelopes 10 :max-pages 5}
                                             ["owner@example.invalid"]
                                             #{[:envelope "broken"] [:envelope "elsewhere"]})]
    (is (= ["<theirs@example.invalid>"] (mapv :message-id (:messages collected))))
    (is (= [] (:errors collected)))
    (is (= [[:envelope "broken"]] (:skipped-reads collected)))))

(deftest a-blank-message-id-never-names-the-message-a-pass-stopped-at-test
  (let [collected (mail-reader/mailbox-mail! (archive-mailbox! [{:id "broken" :messageId " "
                                                                 :message-id "<broken@example.invalid>"}])
                                             {:query-terms [] :sort :newest-first :max-envelopes 10 :max-pages 5
                                              :stop-at-unreadable? true}
                                             ["owner@example.invalid"])]
    (is (= {:stopped-at-unreadable? true :stop-message-id "<broken@example.invalid>"}
           (select-keys collected [:stopped-at-unreadable? :stop-message-id])))))

(deftest failing-provider-is-isolated-as-a-redacted-search-error-test
  (let [mail (reader-mail {:archive {:type :command :mailbox "All Mail"
                                     :search-command ["bb" "-e" "(binding [*out* *err*] (println \"bad page token for friend@example.invalid\")) (System/exit 4)"
                                                      "{page}"]
                                     :read-command read-command}})
        [mailbox] (mail-reader/mail-providers! mail)
        collected (mail-reader/mailbox-mail! mailbox {:query-terms [] :sort :newest-first :page-token "7"
                                                      :max-envelopes 10 :max-pages 5}
                                             ["owner@example.invalid"])]
    (is (= [] (:messages collected)))
    (is (= [{:provider :archive :phase :search :gap :search-failed :error "Mail command failed"
             :page-token-rejected? true}]
           (:errors collected)))
    (is (false? (:history-exhausted? collected)))))

(deftest unexpected-reader-failure-becomes-a-provider-search-error-test
  (let [collected (mail-reader/mailbox-mail! {:descriptor {:id :archive :mailbox "All Mail"} :provider nil}
                                             {:query-terms [] :sort :newest-first :max-envelopes 10 :max-pages 5}
                                             ["owner@example.invalid"])]
    (is (= [] (:messages collected)))
    (is (= [:archive :search :search-failed]
           ((juxt :provider :phase :gap) (first (:errors collected)))))
    (is (false? (:anchor-reached? collected)))
    (is (false? (:history-exhausted? collected)))))

(deftest staged-mcp-mail-is-read-through-the-reader-and-left-to-the-caller-test
  (let [mail (reader-mail {:assistant {:type :mcp :mailbox "All Mail"}})
        staged-file (str (.getParentFile (io/file (:reader-config mail))) "/assistant.staged.json")
        envelope (fn [id] {:id id :messageId (str "<" id "@example.invalid>")})
        message (fn [id] {:id id :messageId (str "<" id "@example.invalid>") :date "2026-12-01T00:00:00Z"
                          :from {:email "friend@example.invalid"} :text "Could you answer?"})]
    (Files/createFile (.toPath (io/file staged-file))
                      (into-array [(PosixFilePermissions/asFileAttribute
                                    (PosixFilePermissions/fromString "rw-------"))]))
    (spit staged-file (json/write-str {:pages [{:envelopes [(envelope "one") (envelope "missing")]}]
                                       :reads [(message "one")]}))
    (let [staged (mail-reader/staged-mail! (assoc mail :max-envelopes 10 :max-pages 5)
                                           :assistant staged-file ["owner@example.invalid"])]
      (is (= [["<one@example.invalid>" :incoming]] (mapv (juxt :message-id :direction) (:messages staged))))
      (is (= [[:assistant :read :message-unreadable "missing"]]
             (mapv (juxt :provider :phase :gap :envelope-id) (:errors staged))))
      (is (not (str/includes? (pr-str (:errors staged)) "example.invalid")))
      (is (.exists (io/file staged-file))))))
