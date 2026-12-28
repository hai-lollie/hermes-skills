(ns unanswered-email-follow-up.config-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is use-fixtures]]
            [unanswered-email-follow-up.mail-fixture :as fixture]
            [unanswered-email-follow-up.plugin.config :as config]))

(use-fixtures :each fixture/delete-workspaces)

(deftest home-placeholders-expand-only-when-needed-test
  (is (= "/absolute/path"
         (config/expand-runtime-path "/absolute/path" {"HERMES_HOME" "/custom"})))
  (is (= "/custom/state.edn"
         (config/expand-runtime-path "${HERMES_HOME}/state.edn" {"HERMES_HOME" "/custom"})))
  (is (thrown? clojure.lang.ExceptionInfo
               (config/expand-runtime-path "${HOME}/state.edn" {})))
  (is (thrown? clojure.lang.ExceptionInfo
               (config/expand-runtime-path "${HERMES_HOME}/state.edn" {}))))

(deftest default-backfill-paths-live-outside-the-skill-repository-test
  (is (= "${HERMES_HOME}/unanswered-email-follow-up/backfill-cursors.edn"
         (:backfill-file (read-string (slurp "config.edn"))))))

(deftest default-budgets-finish-backfill-in-large-chunks-and-keep-incremental-under-its-cap-test
  (let [settings (read-string (slurp "config.edn"))]
    (is (= {:backfill-chunk-size 1000 :incremental-overlap-days 7 :max-envelopes 2000}
           (assoc (select-keys settings [:backfill-chunk-size :incremental-overlap-days])
                  :max-envelopes (get-in settings [:mail :max-envelopes]))))))

(deftest private-local-config-merges-over-public-mail-settings-test
  (let [workspace (java.nio.file.Files/createTempDirectory
                   "follow-up-config-merge-" (make-array java.nio.file.attribute.FileAttribute 0))
        config-file (str workspace "/config.edn")
        local-file (str workspace "/config.local.edn")]
    (try
      (spit config-file (pr-str {:unanswered-after-days 7
                                 :mail {:reader-config "../email-reader/config.edn"
                                        :providers []
                                        :max-envelopes 500}
                                 :own-addresses []}))
      (spit local-file (pr-str {:mail {:providers [:gmail :proton]}
                                :own-addresses ["owner@example.invalid"]}))
      (is (= {:unanswered-after-days 7
              :mail {:reader-config (str (.normalize (.resolve (.getParent workspace)
                                                               "email-reader/config.edn")))
                     :providers [:gmail :proton]
                     :max-envelopes 500}
              :own-addresses ["owner@example.invalid"]}
             (config/load-config! config-file)))
      (finally
        (java.nio.file.Files/deleteIfExists (.toPath (java.io.File. local-file)))
        (java.nio.file.Files/deleteIfExists (.toPath (java.io.File. config-file)))
        (java.nio.file.Files/deleteIfExists workspace)))))

(deftest only-two-maps-are-merged-and-any-other-local-value-wins-test
  (let [workspace (fixture/workspace! "follow-up-config-replace-test")
        config-file (str workspace "/config.edn")
        loaded (fn [public-schedule local-schedule]
                 (spit config-file (pr-str {:schedule public-schedule}))
                 (spit (str workspace "/config.local.edn") (pr-str {:schedule local-schedule}))
                 (:schedule (config/load-config! config-file)))]
    (is (= {:timezone "UTC" :times ["09:00"]} (loaded {:timezone "UTC" :times ["08:00"]} {:times ["09:00"]})))
    (is (nil? (loaded {:timezone "UTC"} nil)))
    (is (= "off" (loaded {:timezone "UTC"} "off")))
    (is (= {:timezone "UTC"} (loaded "off" {:timezone "UTC"})))))

(deftest backfill-numeric-settings-require-positive-integers-test
  (let [config-file (java.nio.file.Files/createTempFile
                     "follow-up-config-validation-" ".edn"
                     (make-array java.nio.file.attribute.FileAttribute 0))]
    (doseq [setting [:backfill-chunk-size :incremental-overlap-days]
            invalid [0 -1 1.5 "2" nil]]
      (spit (str config-file) (pr-str {setting invalid}))
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"positive integer"
                            (config/load-config! (str config-file)))
          (str setting " accepted " (pr-str invalid))))
    (doseq [setting [:backfill-chunk-size :incremental-overlap-days]]
      (spit (str config-file) (pr-str {setting 1}))
      (is (= 1 (setting (config/load-config! (str config-file))))))
    (java.nio.file.Files/deleteIfExists config-file)))

(deftest report-max-age-is-a-year-by-default-and-nil-disables-it-test
  (let [config-file (java.nio.file.Files/createTempFile
                     "follow-up-config-age-" ".edn" (make-array java.nio.file.attribute.FileAttribute 0))]
    (try
      (is (= 365 (:report-max-age-days (read-string (slurp "config.edn")))))
      (doseq [invalid [0 -1 1.5 "365"]]
        (spit (str config-file) (pr-str {:report-max-age-days invalid}))
        (is (thrown-with-msg? clojure.lang.ExceptionInfo #"positive integer"
                              (config/load-config! (str config-file)))
            (pr-str invalid)))
      (doseq [valid [nil 30]]
        (spit (str config-file) (pr-str {:report-max-age-days valid}))
        (is (= valid (:report-max-age-days (config/load-config! (str config-file))))))
      (finally
        (java.nio.file.Files/deleteIfExists config-file)))))

(deftest day-limits-that-reach-past-the-calendar-are-refused-by-name-test
  (let [config-file (java.nio.file.Files/createTempFile
                     "follow-up-config-days-" ".edn" (make-array java.nio.file.attribute.FileAttribute 0))
        loaded! (fn [setting days]
                  (spit (str config-file) (pr-str {setting days}))
                  (setting (config/load-config! (str config-file))))]
    (try
      (doseq [setting [:unanswered-after-days :report-max-age-days]]
        (is (= 1000000 (loaded! setting 1000000)))
        (is (nil? (loaded! setting nil)))
        (doseq [days [1000001 Long/MAX_VALUE]]
          (is (= {:setting setting :value days}
                 (try (loaded! setting days) (catch clojure.lang.ExceptionInfo refused (ex-data refused))))
              (pr-str setting days))))
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #":unanswered-after-days must be a positive integer"
                            (loaded! :unanswered-after-days 0)))
      (finally
        (java.nio.file.Files/deleteIfExists config-file)))))

(deftest stuck-read-skips-need-a-positive-run-count-or-nil-test
  (let [config-file (java.nio.file.Files/createTempFile
                     "follow-up-config-stuck-" ".edn" (make-array java.nio.file.attribute.FileAttribute 0))]
    (try
      (is (= 3 (:stuck-read-skip-after-runs (read-string (slurp "config.edn")))))
      (doseq [invalid [0 -1 1.5 "3"]]
        (spit (str config-file) (pr-str {:stuck-read-skip-after-runs invalid}))
        (is (thrown-with-msg? clojure.lang.ExceptionInfo #"stuck-read-skip-after-runs must be a positive integer"
                              (config/load-config! (str config-file)))
            (pr-str invalid)))
      (doseq [valid [nil 1 5]]
        (spit (str config-file) (pr-str {:stuck-read-skip-after-runs valid}))
        (is (= valid (:stuck-read-skip-after-runs (config/load-config! (str config-file))))))
      (finally
        (java.nio.file.Files/deleteIfExists config-file)))))

(deftest skipped-reads-expire-after-thirty-days-unless-nil-test
  (let [config-file (java.nio.file.Files/createTempFile
                     "follow-up-config-expiry-" ".edn" (make-array java.nio.file.attribute.FileAttribute 0))]
    (try
      (is (= 30 (:skipped-read-expiry-days (read-string (slurp "config.edn")))))
      (doseq [invalid [0 -1 1.5 "30"]]
        (spit (str config-file) (pr-str {:skipped-read-expiry-days invalid}))
        (is (thrown-with-msg? clojure.lang.ExceptionInfo #"skipped-read-expiry-days must be a positive integer"
                              (config/load-config! (str config-file)))
            (pr-str invalid)))
      (doseq [valid [nil 1 30]]
        (spit (str config-file) (pr-str {:skipped-read-expiry-days valid}))
        (is (= valid (:skipped-read-expiry-days (config/load-config! (str config-file))))))
      (finally
        (java.nio.file.Files/deleteIfExists config-file)))))

(deftest readme-separates-mcp-staging-from-resumable-backfill-test
  (let [readme (slurp "README.md")
        mcp-section (second (re-find #"(?ms)^## Staged MCP workflow\n(.*?)(?=^## )" readme))
        backfill-section (second (re-find #"(?ms)^## Resumable backfill\n(.*?)(?=^## )" readme))]
    (is (string? mcp-section))
    (is (string? backfill-section))
    (is (not (str/includes? (str mcp-section) ":backfill")))
    (is (str/includes? (str mcp-section) ":staged-file"))
    (is (str/includes? (str backfill-section) "`:scan` reports the history read so far"))
    (is (str/includes? (str backfill-section) ":partial-history? true"))
    (is (str/includes? (str backfill-section) "Undecodable envelopes skipped"))))

(deftest lifecycle-example-includes-synthetic-fingerprint-and-collection-test
  (let [example (read-string (slurp "backfill-cursors.example.edn"))]
    (is (= "synthetic-fingerprint" (:fingerprint example)))
    (is (= "backfill-synthetic-fingerprint" (:collection-id example)))))

(deftest readme-explains-fingerprint-isolation-and-incremental-resume-test
  (let [readme (slurp "README.md")]
    (is (str/includes? readme "deterministic fingerprint"))
    (is (str/includes? readme "new isolated collection"))
    (is (str/includes? readme "incremental-last-message-id"))
    (is (str/includes? readme "newest-first"))
    (is (str/includes? readme "cursor is absent from the overlap"))
    (is (str/includes? readme "normalized, sorted own-addresses"))
    (is (str/includes? readme "missing fingerprint"))
    (is (str/includes? readme "duplicate provider IDs"))
    (is (str/includes? readme "MCP staging requires a `:mcp` descriptor"))
    (is (str/includes? readme "legacy fingerprint"))
    (is (str/includes? readme "providers.local.edn"))))

(deftest public-skill-delegates-personal-drafting-to-an-external-overlay-test
  (let [skill (slurp "SKILL.md")]
    (is (not (str/includes? skill (str "Lol" "lie"))))
    (is (not (str/includes? skill "20-50")))
    (is (not (str/includes? skill "shared memory")))
    (is (str/includes? skill "external private overlay"))))

(deftest committed-tests-contain-no-real-owner-identifiers-test
  (let [real-owner (str/lower-case (str "Lol" "lie"))
        test-sources (map #(slurp %)
                          (filter #(and (.isFile %) (str/ends-with? (.getName %) ".clj"))
                                  (file-seq (java.io.File. "test"))))
        owner-identifiers-absent? (not-any? #(str/includes? (str/lower-case %) real-owner) test-sources)]
    (is owner-identifiers-absent? "Committed tests must not contain real owner identifiers")
    (is (str/includes? (slurp "test/unit/unanswered_email_follow_up/config_test.clj") "Owner Canary"))))

(deftest documented-commands-read-providers-from-config-test
  (doseq [doc ["command.md" "README.md"]
          :let [commands (re-seq #"clojure -X:run :command[^\n]*" (slurp doc))]]
    (is (seq commands) doc)
    (doseq [command commands]
      (is (not (str/includes? command ":providers")) command)
      (is (not (str/includes? command ":messages-file")) command))))

(deftest cron-jobs-load-email-reader-with-this-skill-test
  (is (str/includes? (slurp "SKILL.md") "skills: [\"email-reader\", \"unanswered-email-follow-up\"]")))

(deftest command-doc-explains-safe-page-token-and-within-page-resume-test
  (let [command-doc (slurp "command.md")]
    (is (str/includes? command-doc "fully collected"))
    (is (str/includes? command-doc "envelope ID of the last message read"))
    (is (str/includes? command-doc "provider page token"))
    (is (str/includes? command-doc "blank or invalid page token"))
    (is (str/includes? command-doc "current page token"))
    (is (str/includes? command-doc "provider error"))))
