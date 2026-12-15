(ns unanswered-email-follow-up.mail-provider-test
  (:require [clojure.string :as str]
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
