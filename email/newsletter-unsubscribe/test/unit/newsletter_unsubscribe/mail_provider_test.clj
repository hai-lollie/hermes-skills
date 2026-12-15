(ns newsletter-unsubscribe.mail-provider-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [newsletter-unsubscribe.plugin.mail-provider :as mail]))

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

(deftest envelope-identity-supports-a-read-without-an-rfc-message-id-test
  (let [collected (mail/collect-mail!
                   [(command-provider "[{\"id\":\"envelope-one\"}]" "{}")] {})]
    (is (empty? (:errors collected)))
    (is (= 1 (count (:messages collected))))
    (is (= "envelope-one" (get-in collected [:messages 0 :envelope-id])))))
