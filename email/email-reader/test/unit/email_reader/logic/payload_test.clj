(ns email-reader.logic.payload-test
  (:require [clojure.test :refer [deftest is testing]]
            [email-reader.logic.payload :as payload]))

(defn- refusal
  "The failure message of a payload the reader refuses."
  [call]
  (try
    (call)
    ::accepted
    (catch clojure.lang.ExceptionInfo failure
      (ex-message failure))))

(deftest message-for-envelope-sender-test
  (testing "an empty sender list in the read falls back to the envelope sender"
    (is (= {:id "7" :from []}
           (payload/message-for-envelope {:id "7" :from []} {:id "7" :from [{:email "shop@example.invalid"}]}))))
  (testing "a message without any sender is refused"
    (is (= "Invalid mail message payload"
           (refusal #(payload/message-for-envelope {:id "7" :from []} {:id "7" :from []}))))))

(deftest message-for-envelope-body-types-test
  (testing "a read whose text, HTML or body is not a string is refused, so consumers never receive it"
    (doseq [field [:text :html :body]]
      (is (= "Invalid mail message payload"
             (refusal #(payload/message-for-envelope {:id "7" :from [{:email "shop@example.invalid"}] field 42}
                                                     {:id "7"})))))))
