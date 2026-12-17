(ns unanswered-email-follow-up.mail-provider-test
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [unanswered-email-follow-up.plugin.mail-provider :as mail]))

(defn- command-provider
  [search-payload read-payload]
  (mail/command-provider!
   {:id :command-test
    :type :command
    :mailbox "All Mail"
    :timeout-ms 50
    :search-command ["bb" "-e" (str "(println " (pr-str search-payload) ")")]
    :read-command ["bb" "-e" (str "(println " (pr-str read-payload) ")")]}))

(deftest invalid-search-shapes-become-provider-errors-test
  (doseq [payload ["{}" "{\"error\":\"expired\"}" "null"]]
    (let [collected (mail/collect-mail! [(command-provider payload "null")] {})]
      (is (= 1 (count (:errors collected))))
      (is (empty? (:messages collected)))))
  (let [collected (mail/collect-mail! [(command-provider "[]" "null")] {})]
    (is (empty? (:errors collected)))
    (is (empty? (:messages collected)))))

(deftest null-read-becomes-a-provider-error-test
  (let [collected (mail/collect-mail! [(command-provider "[{\"id\":\"one\"}]" "null")] {})]
    (is (= 1 (count (:errors collected))))
    (is (empty? (:messages collected)))))

(deftest command-provider-follows-next-page-test
  (let [provider (mail/command-provider!
                  {:id :paged-test
                   :type :command
                   :mailbox "All Mail"
                   :timeout-ms 50
                   :search-command ["bb" "-e"
                                    (str "(println (if (= \"1\" (first *command-line-args*)) "
                                         (pr-str "{\"envelopes\":[{\"id\":\"one\"}],\"nextPage\":\"2\"}")
                                         " "
                                         (pr-str "{\"envelopes\":[{\"id\":\"two\"}]}")
                                         "))")
                                    "{page}"]
                   :read-command ["bb" "-e" "(println \"null\")"]})
        collected ((:search! provider) {})]
    (is (= ["one" "two"] (mapv :id (:envelopes collected))))
    (is (empty? (:errors collected)))))

(deftest later-page-search-failure-preserves-earlier-envelopes-test
  (let [provider (mail/command-provider!
                  {:id :later-page-failure-test
                   :type :command
                   :mailbox "All Mail"
                   :timeout-ms 50
                   :search-command ["bb" "-e"
                                    (str "(if (= \"1\" (first *command-line-args*)) "
                                         "(println \"{\\\"envelopes\\\":[{\\\"id\\\":\\\"one\\\"}],\\\"nextPage\\\":\\\"2\\\"}\") "
                                         "(throw (ex-info \"temporary search failure for recipient@example.invalid\" {})))")
                                    "{page}"]
                   :read-command ["bb" "-e"
                                  "(println \"{\\\"id\\\":\\\"one\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.invalid\\\"}}\")"]})
        collected (mail/collect-mail! [provider] {})]
    (is (= ["one"] (mapv :envelope-id (:messages collected))))
    (is (= 1 (count (:errors collected))))
    (is (= :search (get-in collected [:errors 0 :phase])))
    (is (false? (:history-exhausted? collected)))
    (is (= {:next-page nil :page-complete? nil}
           (select-keys (get-in collected [:search-metadata [:later-page-failure-test "All Mail"]])
                        [:next-page :page-complete?])))
    (is (not (str/includes? (pr-str (:errors collected)) "recipient@example.invalid")))))

(deftest missing-page-placeholder-reports-incomplete-coverage-test
  (let [provider (command-provider "{\"envelopes\":[{\"id\":\"one\"}],\"nextPage\":\"2\"}" "null")
        collected ((:search! provider) {})]
    (is (= ["one"] (mapv :id (:envelopes collected))))
    (is (str/includes? (str (get-in collected [:errors 0 :error])) "{page}"))))

(deftest pagination-cap-preserves-envelopes-and-reports-coverage-test
  (let [provider (mail/command-provider!
                  {:id :cap-test
                   :type :command
                   :mailbox "All Mail"
                   :timeout-ms 50
                   :search-command ["bb" "-e"
                                    "(println \"{\\\"envelopes\\\":[{\\\"id\\\":\\\"one\\\"}],\\\"nextPage\\\":\\\"2\\\"}\")"
                                    "{page}"]
                   :read-command ["bb" "-e" "(println \"null\")"]})
        collected ((:search! provider) {:max-envelopes 1})]
    (is (= ["one"] (mapv :id (:envelopes collected))))
    (is (str/includes? (str (get-in collected [:errors 0 :error])) "pagination cap reached"))))

(deftest oversized-final-page-reports-pagination-cap-test
  (let [provider (command-provider "{\"envelopes\":[{\"id\":\"one\"},{\"id\":\"two\"}]}" "null")
        collected ((:search! provider) {:max-envelopes 1})]
    (is (= ["one"] (mapv :id (:envelopes collected))))
    (is (str/includes? (str (get-in collected [:errors 0 :error])) "pagination cap reached"))))

(deftest command-search-builds-incremental-and-bootstrap-queries-test
  (let [query-file (java.nio.file.Files/createTempFile
                    "follow-up-query-" ".edn"
                    (make-array java.nio.file.attribute.FileAttribute 0))
        provider (mail/command-provider!
                  {:id :query-test
                   :type :command
                   :mailbox "All Mail"
                   :timeout-ms 50
                   :search-command ["bb" "-e"
                                    (str "(spit " (pr-str (str query-file))
                                         " (pr-str *command-line-args*)) (println \"[]\")")
                                    "--mailbox" "{mailbox}" "--sort" "{sort}"
                                    "--query" "{query-terms}" "--page" "{page}" "--json"]
                   :read-command ["bb" "-e" "(println \"null\")"]})
        incremental ((:search! provider) {:lookback-days 45
                                          :query-terms ["-is:draft" "subject:diploma"]
                                          :sort-order "oldest-first"})
        incremental-args (read-string (slurp (str query-file)))
        bootstrap ((:search! provider) {:query-terms [] :sort-order "oldest-first"})
        bootstrap-args (read-string (slurp (str query-file)))]
    (is (empty? (:errors incremental)))
    (is (empty? (:errors bootstrap)))
    (is (= ["--mailbox" "All Mail" "--sort" "oldest-first" "--query"
            "date:45d -is:draft subject:diploma" "--page" "1" "--json"]
           incremental-args))
    (is (= ["--mailbox" "All Mail" "--sort" "oldest-first" "--page" "1" "--json"]
           bootstrap-args))
    (java.nio.file.Files/deleteIfExists query-file)))

(deftest command-search-preserves-the-legacy-json-query-placeholder-test
  (let [query-file (java.nio.file.Files/createTempFile
                    "follow-up-legacy-query-" ".edn"
                    (make-array java.nio.file.attribute.FileAttribute 0))
        provider (mail/command-provider!
                  {:id :legacy-query-test
                   :type :command
                   :mailbox "All Mail"
                   :timeout-ms 50
                   :search-command ["bb" "-e"
                                    (str "(spit " (pr-str (str query-file))
                                         " (pr-str *command-line-args*)) (println \"[]\")")
                                    "--json" "{query}"]
                   :read-command ["bb" "-e" "(println \"null\")"]})
        search-query {:query-terms ["-is:draft"]
                      :own-addresses ["owner@example.invalid"]
                      :sort-order "oldest-first"}]
    ((:search! provider) search-query)
    (is (= ["--json" (json/write-str search-query)]
           (read-string (slurp (str query-file)))))
    (java.nio.file.Files/deleteIfExists query-file)))

(deftest command-search-resumes-after-an-rfc-message-id-test
  (let [provider (mail/command-provider!
                  {:id :resume-test
                   :type :command
                   :mailbox "All Mail"
                   :timeout-ms 50
                   :search-command ["bb" "-e"
                                    (str "(println (if (= \"1\" (first *command-line-args*)) "
                                         (pr-str "{\"envelopes\":[{\"id\":\"one\",\"messageId\":\"<one@example.invalid>\"},{\"id\":\"two\",\"messageId\":\" \",\"message-id\":\"<two@example.invalid>\"}],\"nextPage\":\"2\"}")
                                         " "
                                         (pr-str "{\"envelopes\":[{\"id\":\"three\",\"messageId\":\"<three@example.invalid>\"},{\"id\":\"four\",\"messageId\":\"<four@example.invalid>\"}]}")
                                         "))")
                                    "{page}"]
                   :read-command ["bb" "-e" "(println \"null\")"]})
        collected ((:search! provider) {:resume-after-message-id "<two@example.invalid>"
                                        :max-envelopes 2})]
    (is (= ["three" "four"] (mapv :id (:envelopes collected))))
    (is (empty? (:errors collected)))
    (is (true? (:history-exhausted? collected)))))

(deftest missing-rfc-resume-anchor-reports-a-coverage-gap-test
  (let [provider (command-provider "{\"envelopes\":[{\"id\":\"one\",\"messageId\":\"<one@example.invalid>\"}]}" "null")
        collected ((:search! provider) {:resume-after-message-id "<missing@example.invalid>"})]
    (is (empty? (:envelopes collected)))
    (is (str/includes? (str (get-in collected [:errors 0 :error])) "Backfill cursor not found"))))

(deftest newest-first-search-stops-before-incremental-anchor-test
  (let [provider (command-provider
                  "{\"envelopes\":[{\"id\":\"new-two\",\"messageId\":\"<new-two@example.invalid>\"},{\"id\":\"new-one\",\"messageId\":\"<new-one@example.invalid>\"},{\"id\":\"anchor\",\"messageId\":\"\",\"message-id\":\"<anchor@example.invalid>\"},{\"id\":\"older\",\"messageId\":\"<older@example.invalid>\"}]}"
                  "null")
        collected ((:search! provider) {:resume-before-message-id "<anchor@example.invalid>"
                                        :sort-order "newest-first"})]
    (is (= ["new-two" "new-one"] (mapv :id (:envelopes collected))))
    (is (empty? (:errors collected)))
    (is (true? (:history-exhausted? collected)))))

(deftest incremental-anchor-with-next-page-completes-two-fetches-without-pagination-errors-test
  (let [provider (mail/command-provider!
                  {:id :terminal-anchor-test :type :command :mailbox "All Mail"
                   :timeout-ms 50 :max-pages 1
                   :search-command ["bb" "-e"
                                    "(println \"{\\\"envelopes\\\":[{\\\"id\\\":\\\"new\\\",\\\"messageId\\\":\\\"<new@example.invalid>\\\"},{\\\"id\\\":\\\"anchor\\\",\\\"messageId\\\":\\\"<anchor@example.invalid>\\\"}],\\\"nextPage\\\":\\\"1\\\"}\")"]
                   :read-command ["bb" "-e" "(println \"null\")"]})
        first-run ((:search! provider) {} {:incremental-last-message-id "<anchor@example.invalid>"})
        second-run ((:search! provider) {} {:incremental-last-message-id "<new@example.invalid>"})]
    (is (= ["new"] (mapv :id (:envelopes first-run))))
    (is (empty? (:errors first-run)))
    (is (true? (:history-exhausted? first-run)))
    (is (empty? (:envelopes second-run)))
    (is (empty? (:errors second-run)))
    (is (true? (:history-exhausted? second-run)))))

(deftest oversized-pre-anchor-page-reports-cap-and-two-runs-retain-all-new-messages-test
  (let [provider (command-provider
                  "{\"envelopes\":[{\"id\":\"new-three\",\"messageId\":\"<new-three@example.invalid>\"},{\"id\":\"new-two\",\"messageId\":\"<new-two@example.invalid>\"},{\"id\":\"new-one\",\"messageId\":\"<new-one@example.invalid>\"},{\"id\":\"anchor\",\"messageId\":\"<anchor@example.invalid>\"}]}"
                  "null")
        first-run ((:search! provider) {:resume-before-message-id "<anchor@example.invalid>"
                                        :max-envelopes 2 :sort-order "newest-first"})
        second-run ((:search! provider) {:max-envelopes 2 :sort-order "newest-first"}
                                        {:incremental-last-message-id "<anchor@example.invalid>"
                                         :incremental-continuation-message-id "<new-three@example.invalid>"})]
    (is (= ["new-three" "new-two"] (mapv :id (:envelopes first-run))))
    (is (= 2 (count (:envelopes first-run))))
    (is (some #(str/includes? (:error %) "incremental pagination cap reached")
              (:errors first-run)))
    (is (false? (:history-exhausted? first-run)))
    (is (= ["new-two" "new-one"] (mapv :id (:envelopes second-run))))
    (is (= 2 (count (:envelopes second-run))))
    (is (empty? (:errors second-run)))
    (is (true? (:history-exhausted? second-run)))))

(deftest multi-page-incremental-caps-continue-after-prefix-before-prior-anchor-test
  (let [base-provider {:id :continuation-test :type :command :mailbox "All Mail"
                       :timeout-ms 50 :max-envelopes 1
                       :search-command ["bb" "-e"
                                        (str "(println (cond (= \"1\" (first *command-line-args*)) "
                                             (pr-str "{\"envelopes\":[{\"id\":\"new-three\",\"messageId\":\"<new-three@example.invalid>\"}],\"nextPage\":\"2\"}")
                                             " (= \"2\" (first *command-line-args*)) "
                                             (pr-str "{\"envelopes\":[{\"id\":\"new-two\",\"messageId\":\"<new-two@example.invalid>\"}],\"nextPage\":\"3\"}")
                                             " :else "
                                             (pr-str "{\"envelopes\":[{\"id\":\"new-one\",\"messageId\":\"<new-one@example.invalid>\"},{\"id\":\"anchor\",\"messageId\":\"<anchor@example.invalid>\"}]}")
                                             "))")
                                        "{page}"]
                       :read-command ["bb" "-e" "(println \"null\")"]}
        run (fn [cursor]
              ((:search! (mail/command-provider! (assoc base-provider :incremental-cursor cursor))) {}))
        first-run (run {:incremental-last-message-id "<anchor@example.invalid>"})
        second-run (run {:incremental-last-message-id "<anchor@example.invalid>"
                         :incremental-continuation-message-id "<new-three@example.invalid>"})
        third-run (run {:incremental-last-message-id "<anchor@example.invalid>"
                        :incremental-continuation-message-id "<new-two@example.invalid>"})]
    (is (= ["new-three"] (mapv :id (:envelopes first-run))))
    (is (= ["new-two"] (mapv :id (:envelopes second-run))))
    (is (= ["new-one"] (mapv :id (:envelopes third-run))))
    (is (every? #(some (fn [error] (str/includes? (:error error) "incremental pagination cap reached"))
                       (:errors %))
                [first-run second-run]))
    (is (empty? (:errors third-run)))
    (is (true? (:history-exhausted? third-run)))
    (is (= ["new-three" "new-two" "new-one"]
           (mapv :id (mapcat :envelopes [first-run second-run third-run]))))))

(deftest missing-incremental-anchor-within-overlap-is-a-coverage-error-test
  (let [provider (command-provider
                  "{\"envelopes\":[{\"id\":\"new\",\"messageId\":\"<new@example.invalid>\"},{\"id\":\"old\",\"messageId\":\"<old@example.invalid>\"}]}"
                  "null")
        collected ((:search! provider) {:resume-before-message-id "<expired@example.invalid>"
                                        :sort-order "newest-first"})]
    (is (some #(str/includes? (:error %) "Incremental cursor not found within overlap")
              (:errors collected)))
    (is (false? (:history-exhausted? collected)))))

(deftest unique-empty-pagination-pages-hit-a-visible-page-cap-test
  (let [provider (mail/command-provider!
                  {:id :page-cap-test
                   :type :command
                   :mailbox "All Mail"
                   :timeout-ms 50
                   :search-command ["bb" "-e"
                                    (str "(let [page (parse-long (first *command-line-args*))] "
                                         "(println (str \"{\\\"envelopes\\\":[],\\\"nextPage\\\":\\\"\" "
                                         "(inc page) \"\\\"}\")))")
                                    "{page}"]
                   :read-command ["bb" "-e" "(println \"null\")"]})
        collected ((:search! provider) {:max-pages 3
                                        :resume-after-message-id "<missing@example.invalid>"})]
    (is (empty? (:envelopes collected)))
    (is (some #(str/includes? (:error %) "page cap reached") (:errors collected)))
    (is (false? (:history-exhausted? collected)))))

(deftest provider-page-token-resumes-and-blank-token-falls-back-to-page-one-test
  (let [page-file (java.nio.file.Files/createTempFile
                   "follow-up-page-token-" ".edn"
                   (make-array java.nio.file.attribute.FileAttribute 0))
        provider (mail/command-provider!
                  {:id :page-token-test :type :command :mailbox "All Mail"
                   :timeout-ms 50
                   :search-command ["bb" "-e"
                                    (str "(spit " (pr-str (str page-file))
                                         " (first *command-line-args*)) (println \"[]\")")
                                    "{page}"]
                   :read-command ["bb" "-e" "(println \"null\")"]})]
    ((:search! provider) {:page "2"})
    (is (= "2" (slurp (str page-file))))
    ((:search! provider) {:page "   "})
    (is (= "1" (slurp (str page-file))))
    (java.nio.file.Files/deleteIfExists page-file)))

(deftest nonfinal-cap-requires-positive-resume-anchor-evidence-test
  (let [provider (command-provider
                  "{\"envelopes\":[{\"id\":\"wrong\",\"messageId\":\"<wrong@example.invalid>\"}],\"nextPage\":\"3\"}"
                  "null")
        missing ((:search! provider) {:page "2" :resume-after-message-id "<one@example.invalid>"
                                      :max-envelopes 2 :max-pages 1})
        valid-provider (command-provider
                        "{\"envelopes\":[{\"id\":\"one\",\"messageId\":\"<one@example.invalid>\"}],\"nextPage\":\"3\"}"
                        "null")
        found ((:search! valid-provider) {:page "2" :resume-after-message-id "<one@example.invalid>"
                                          :max-envelopes 2 :max-pages 1})]
    (is (false? (:anchor-found? missing)))
    (is (nil? (:next-page missing)))
    (is (nil? (:page-complete? missing)))
    (is (some #(str/includes? (:error %) "Backfill cursor not found") (:errors missing)))
    (is (true? (:anchor-found? found)))
    (is (= "3" (:next-page found)))
    (is (true? (:page-complete? found)))))

(deftest collect-mail-preserves-history-exhaustion-test
  (let [collected (mail/collect-mail! [(command-provider "[]" "null")] {})]
    (is (true? (:history-exhausted? collected)))))

(deftest collect-mail-exposes-search-metadata-per-provider-and-mailbox-test
  (let [providers [{:id :provider-a :mailbox "A"
                    :search! (fn [_] {:envelopes [] :next-page "a2" :page-complete? true})
                    :read! (fn [_] (throw (ex-info "unused" {})))}
                   {:id :provider-b :mailbox "B"
                    :search! (fn [_] {:envelopes [] :next-page "b1" :page-complete? false})
                    :read! (fn [_] (throw (ex-info "unused" {})))}]
        collected (mail/collect-mail! providers {})]
    (is (= {[:provider-a "A"] {:next-page "a2" :page-complete? true}
            [:provider-b "B"] {:next-page "b1" :page-complete? false}}
           (into {}
                 (map (fn [[cursor-key metadata]]
                        [cursor-key (select-keys metadata [:next-page :page-complete?])]))
                 (:search-metadata collected))))))

(deftest subprocess-timeout-returns-an-error-and-cleans-up-test
  (let [provider (mail/command-provider!
                  {:id :slow-test
                   :type :command
                   :mailbox "All Mail"
                   :timeout-ms 50
                   :search-command ["bb" "-e" "(Thread/sleep 500) (println \"[]\")"]
                   :read-command ["bb" "-e" "(println \"null\")"]})
        collected (mail/collect-mail! [provider] {})]
    (is (= 1 (count (:errors collected))))
    (is (str/includes? (get-in collected [:errors 0 :error]) "timed out"))))

(deftest one-failed-envelope-does-not-discard-valid-messages-test
  (let [provider (mail/command-provider!
                  {:id :partial-test
                   :type :command
                   :mailbox "All Mail"
                   :search-command ["bb" "-e" "(println \"[{\\\"id\\\":\\\"good\\\"},{\\\"id\\\":\\\"bad\\\"}]\")"]
                   :read-command ["bb" "-e"
                                  (str "(if (= \"bad\" (first *command-line-args*)) "
                                       "(throw (ex-info \"read failed\" {})) "
                                       "(println \"{\\\"id\\\":\\\"good\\\",\\\"from\\\":{\\\"email\\\":\\\"friend@example.com\\\"}}\"))")
                                  "{message-id}"]})
        collected (mail/collect-mail! [provider] {})]
    (is (= 1 (count (:messages collected))))
    (is (= 1 (count (:errors collected))))
    (is (= "good" (get-in collected [:messages 0 :envelope-id])))))

(deftest blank-sender-is-a-per-envelope-validation-error-test
  (let [collected (mail/collect-mail!
                   [(command-provider "[{\"id\":\"one\"}]"
                                      "{\"id\":\"one\",\"from\":{\"email\":\"  \"}}")] {})]
    (is (= 1 (count (:errors collected))))
    (is (empty? (:messages collected)))))

(deftest camelcase-envelope-rfc-id-alone-satisfies-payload-identity-test
  (doseq [payload ["{\"from\":{\"email\":\"friend@example.invalid\"}}"
                   "{\"id\":\" \",\"from\":{\"email\":\"friend@example.invalid\"}}"]]
    (let [collected (mail/collect-mail!
                     [(command-provider "[{\"messageId\":\"<envelope-only@example.invalid>\"}]" payload)] {})]
      (is (empty? (:errors collected)))
      (is (= ["<envelope-only@example.invalid>"]
             (mapv :message-id (:messages collected)))))))

(deftest payload-and-envelope-id-mismatch-is-a-validation-error-test
  (let [collected (mail/collect-mail!
                   [(command-provider "[{\"id\":\"envelope-a\"}]"
                                      "{\"id\":\"payload-b\",\"from\":{\"email\":\"friend@example.com\"}}")] {})]
    (is (= 1 (count (:errors collected))))
    (is (empty? (:messages collected)))))

(deftest provider-errors-redact-addresses-before-fetch-output-test
  (let [provider {:id :privacy-test
                  :search! (fn [_] [{:id "one"}])
                  :read! (fn [_]
                           (throw (ex-info "read failed for recipient@example.com" {})))}
        collected (mail/collect-mail! [provider] {})]
    (is (not (str/includes? (pr-str (:errors collected)) "recipient@example.com")))
    (is (str/includes? (pr-str (:errors collected)) "redacted-email"))))

(deftest output-inheriting-descendant-cannot-extend-the-command-deadline-test
  (let [pid-file (java.nio.file.Files/createTempFile
                  "follow-up-child-" ".pid"
                  (make-array java.nio.file.attribute.FileAttribute 0))
        provider (mail/command-provider!
                  {:id :inherited-output-test
                   :type :command
                   :mailbox "All Mail"
                   :timeout-ms 200
                   :search-command ["python3" "-c"
                                    (str "import subprocess,time; "
                                         "child=subprocess.Popen([\"sleep\",\"2\"]); "
                                         "open(r\"" pid-file "\",\"w\").write(str(child.pid)); "
                                         "print(\"[]\",flush=True); time.sleep(0.1)")]
                   :read-command ["bb" "-e" "(println \"null\")"]})
        started (System/nanoTime)
        collected (mail/collect-mail! [provider] {})
        elapsed-ms (/ (- (System/nanoTime) started) 1000000)
        child-handle (java.lang.ProcessHandle/of
                      (Long/parseLong (str/trim (slurp (.toFile pid-file)))))
        child-alive? (and (.isPresent child-handle)
                          (.isAlive (.get child-handle)))]
    (is (str/includes? (get-in collected [:errors 0 :error]) "timed out"))
    (is (< elapsed-ms 1500))
    (is (false? child-alive?))
    (java.nio.file.Files/deleteIfExists pid-file)))
