(ns unanswered-email-follow-up.himalaya-recovery-flow-test
  (:require [clojure.java.shell :as shell]
            [clojure.test :refer [deftest is use-fixtures]]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]]
            [unanswered-email-follow-up.logic.backfill :as backfill]
            [unanswered-email-follow-up.mail-fixture :as fixture]
            [unanswered-email-follow-up.plugin.cli :as cli]
            [unanswered-email-follow-up.plugin.follow-up-store :as store]))

(use-fixtures :each fixture/delete-workspaces)

(deftest restaged-successful-reply-exits-zero-test
  (let [workspace (fixture/workspace! "follow-up-fake-himalaya-test")
        himalaya (fixture/fake-himalaya! workspace)
        search! #(:exit (shell/sh himalaya "envelope" "search" "--page-token" "2"))]
    (fixture/himalaya-reply! workspace "search-2" {:envelopes [] :code "page-token-invalid"} 1)
    (is (= 1 (search!)))
    (fixture/himalaya-reply! workspace "search-2" {:envelopes [] :nextPage nil})
    (is (= 0 (search!)))
    (fixture/himalaya-reply! workspace "search-2" {:envelopes [] :code "page-token-invalid"} 1)
    (is (= 1 (search!)))))

(def ^:private cursor-key
  "The cursor key of the stand-in himalaya mailbox."
  [:proton "All Mail"])

(def ^:private refused-page-token
  "Himalaya's answer, exit 1 with empty stderr, for a page token it does not know."
  {:envelopes [] :nextPage nil :code "page-token-invalid"
   :error "Invalid page token `zzz`: pass a `nextPage` value as printed"})

(defn- himalaya-mailbox!
  "A workspace whose only mailbox reads the stand-in himalaya; answer its paths."
  [prefix envelope-ids]
  (let [workspace (fixture/workspace! prefix)
        config-file (str workspace "/config.edn")]
    (spit config-file (pr-str {:locale-files [] :messages-dir (str workspace "/messages")
                               :state-file (str workspace "/follow-ups.edn")
                               :backfill-file (str workspace "/backfill.edn")}))
    (fixture/configure-mail! config-file
                             {:own-addresses ["owner@example.invalid"]
                              :himalaya-command (fixture/fake-himalaya! workspace)
                              :providers [{:id :proton :type :himalaya :account "proton" :mailbox "All Mail"}]})
    (fixture/himalaya-reply! workspace "search-zzz" refused-page-token 1)
    (fixture/himalaya-reply! workspace "search-1"
                             {:envelopes (mapv (fn [id] {:id id :messageId (str "<" id "@example.invalid>")})
                                               envelope-ids)
                              :errors [] :nextPage nil})
    (doseq [id envelope-ids]
      (fixture/himalaya-reply! workspace (str "read-" id)
                               {:id id :messageId (str "<" id "@example.invalid>")
                                :date "2026-12-01T00:00:00Z" :from [{:email "friend@example.invalid"}]
                                :text "Could you answer?"}))
    {:workspace workspace :config config-file
     :state-file (str workspace "/follow-ups.edn") :backfill-file (str workspace "/backfill.edn")}))

(defn- save-cursor!
  "Store one cursor for the stand-in mailbox under the current fingerprint."
  [{:keys [config backfill-file]} cursor]
  (store/save-state! backfill-file {:collection-id "synthetic-collection"
                                    :fingerprint (cli/provider-fingerprint (fixture/mail-identity config))
                                    :cursors {cursor-key cursor}}))

(defn- refused-searches
  "How many times the stand-in himalaya was asked for the refused page token."
  [workspace]
  (count (filter #(re-find #"--page-token zzz" %) (fixture/himalaya-calls workspace))))

(defflow backfill-restarts-at-page-one-after-himalaya-refuses-its-page-token-flow
  (let [{:keys [workspace config state-file backfill-file] :as mailbox}
        (himalaya-mailbox! "follow-up-himalaya-backfill-test" ["one" "two"])]
    (flow/flow "a stdout page-token-invalid answer restarts the backfill, which then completes"
               (flow/invoke #(save-cursor! mailbox (assoc (backfill/initial-cursor) :processed-count 4
                                                          :last-message-id "<four@example.invalid>"
                                                          :next-page "zzz" :page-complete? true)))
               (flow/invoke #(cli/main! {:command :backfill :config config}))
               (match? (backfill/initial-cursor)
                       (flow/invoke #(get-in (store/read-state! backfill-file) [:cursors cursor-key])))
               (match? [{:provider :proton :gap :search-failed :page-token-rejected? true}
                        {:provider :proton :error "Provider page token failed; falling back to page one"}]
                       (flow/invoke #(get-in (store/read-state! state-file) [:coverage :errors])))
               (match? 1 (flow/invoke #(refused-searches workspace)))
               (flow/invoke #(cli/main! {:command :backfill :config config}))
               (match? {:complete? true :processed-count 2 :last-message-id "<two@example.invalid>"}
                       (flow/invoke #(get-in (store/read-state! backfill-file) [:cursors cursor-key])))
               (match? ["one" "two"]
                       (flow/invoke #(mapv :envelope-id (store/read-messages!
                                                         (str workspace "/messages/synthetic-collection"))))))))

(defflow incremental-restarts-its-pass-after-himalaya-refuses-its-page-token-flow
  (let [{:keys [workspace config state-file backfill-file] :as mailbox}
        (himalaya-mailbox! "follow-up-himalaya-incremental-test" ["new" "anchor"])
        finished-backfill (assoc (backfill/initial-cursor) :complete? true :phase :incremental
                                 :processed-count 42 :last-message-id "<backfill@example.invalid>")]
    (flow/flow "a stdout page-token-invalid answer restarts only the incremental pass"
               (flow/invoke #(save-cursor! mailbox (assoc finished-backfill
                                                          :next-page "zzz" :page-complete? false
                                                          :incremental-last-message-id "<anchor@example.invalid>"
                                                          :incremental-continuation-message-id "<stale@example.invalid>")))
               (flow/invoke #(cli/main! {:command :fetch :config config}))
               (match? (assoc finished-backfill :incremental-last-message-id "<anchor@example.invalid>")
                       (flow/invoke #(get-in (store/read-state! backfill-file) [:cursors cursor-key])))
               (match? [{:provider :proton :gap :search-failed :page-token-rejected? true}]
                       (flow/invoke #(get-in (store/read-state! state-file) [:coverage :errors])))
               (match? 1 (flow/invoke #(refused-searches workspace)))
               (flow/invoke #(cli/main! {:command :fetch :config config}))
               (match? (assoc finished-backfill :incremental-last-message-id "<new@example.invalid>")
                       (flow/invoke #(get-in (store/read-state! backfill-file) [:cursors cursor-key])))
               (match? [] (flow/invoke #(get-in (store/read-state! state-file) [:coverage :errors]))))))
