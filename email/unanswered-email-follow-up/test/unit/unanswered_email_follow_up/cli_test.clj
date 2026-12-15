(ns unanswered-email-follow-up.cli-test
  (:require [clojure.test :refer [deftest is]]
            [unanswered-email-follow-up.plugin.cli :as cli]
            [unanswered-email-follow-up.plugin.follow-up-store :as store])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(deftest empty-own-addresses-fails-closed-before-fetch-test
  (let [workspace (str (Files/createTempDirectory "follow-up-cli-test" (make-array FileAttribute 0)))
        config-file (str workspace "/config.edn")
        providers-file (str workspace "/providers.edn")
        settings {:locale-files []
                  :messages-dir (str workspace "/messages")
                  :state-file (str workspace "/follow-ups.edn")}]
    (spit config-file (pr-str settings))
    (spit providers-file (pr-str {:own-addresses [] :providers []}))
    (is (thrown? clojure.lang.ExceptionInfo
                 (cli/main! {:command :fetch :config config-file :providers providers-file})))))

(deftest whitespace-own-addresses-fail-closed-before-fetch-test
  (let [workspace (str (Files/createTempDirectory "follow-up-cli-blank-owner-test" (make-array FileAttribute 0)))
        config-file (str workspace "/config.edn")
        providers-file (str workspace "/providers.edn")
        settings {:locale-files []
                  :messages-dir (str workspace "/messages")
                  :state-file (str workspace "/follow-ups.edn")}]
    (spit config-file (pr-str settings))
    (spit providers-file (pr-str {:own-addresses ["   "] :providers []}))
    (is (thrown? clojure.lang.ExceptionInfo
                 (cli/main! {:command :fetch :config config-file :providers providers-file})))))

(deftest mcp-provider-requires-explicit-coverage-acknowledgement-test
  (let [workspace (str (Files/createTempDirectory "follow-up-mcp-coverage-test" (make-array FileAttribute 0)))
        config-file (str workspace "/config.edn")
        providers-file (str workspace "/providers.edn")
        state-file (str workspace "/follow-ups.edn")
        settings {:locale-files []
                  :messages-dir (str workspace "/messages")
                  :state-file state-file}
        provider-config {:own-addresses ["owner@example.com"]
                         :providers [{:id :gmail :type :mcp :mailbox "All Mail"}]}]
    (spit config-file (pr-str settings))
    (spit providers-file (pr-str provider-config))
    (cli/main! {:command :fetch :config config-file :providers providers-file})
    (is (false? (:complete? (:coverage (store/read-state! state-file)))))
    (is (= [:gmail] (:pending-providers (:coverage (store/read-state! state-file)))))
    (cli/main! {:command :record-coverage :config config-file :provider-id :gmail
                :collection-id (:collection-id (:coverage (store/read-state! state-file)))
                :errors []})
    (is (true? (:complete? (:coverage (store/read-state! state-file)))))
    (is (empty? (:pending-providers (:coverage (store/read-state! state-file)))))
    (cli/main! {:command :fetch :config config-file :providers providers-file})
    (cli/main! {:command :record-coverage :config config-file :provider-id :gmail
                :collection-id (:collection-id (:coverage (store/read-state! state-file)))
                :errors [{:error "page cap for recipient@example.com"}]})
    (let [coverage (:coverage (store/read-state! state-file))]
      (is (false? (:complete? coverage)))
      (is (= 1 (count (:errors coverage))))
      (is (not (re-find #"recipient@example.com" (pr-str coverage)))))))

(deftest stale-collection-coverage-is-rejected-test
  (let [workspace (str (Files/createTempDirectory "follow-up-generation-test" (make-array FileAttribute 0)))
        config-file (str workspace "/config.edn")
        providers-file (str workspace "/providers.edn")
        state-file (str workspace "/follow-ups.edn")
        settings {:locale-files [] :messages-dir (str workspace "/messages") :state-file state-file}
        provider-config {:own-addresses ["owner@example.com"]
                         :providers [{:id :gmail :type :mcp :mailbox "All Mail"}]}]
    (spit config-file (pr-str settings))
    (spit providers-file (pr-str provider-config))
    (cli/main! {:command :fetch :config config-file :providers providers-file})
    (let [first-id (:collection-id (:coverage (store/read-state! state-file)))]
      (cli/main! {:command :fetch :config config-file :providers providers-file})
      (let [current-id (:collection-id (:coverage (store/read-state! state-file)))]
        (is (string? current-id))
        (is (not= first-id current-id))
        (is (thrown? clojure.lang.ExceptionInfo
                     (cli/main! {:command :record-coverage :config config-file :provider-id :gmail
                                 :collection-id first-id :errors []})))
        (cli/main! {:command :record-coverage :config config-file :provider-id :gmail
                    :collection-id current-id :errors []})
        (is (true? (:complete? (:coverage (store/read-state! state-file)))))))))
