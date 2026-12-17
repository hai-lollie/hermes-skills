(ns nfe-archiver.mail-reader-flow-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test :refer [match?]]
            [nfe-archiver.plugin.mail-reader :as mail-reader]
            [nfe-archiver.scripted-mail :as scripted-mail]))

(defn- invoice-read
  "A provider read: envelope 1 carries a PDF invoice, the others only a newsletter."
  [envelope]
  {:messageId (str "rfc-" (:id envelope))
   :subject (if (= "1" (:id envelope)) "DANFE" "Newsletter")
   :from [{:email "loja@example.invalid"}]
   :parts (if (= "1" (:id envelope))
            [{:id "5" :role "attachment" :mime "application/pdf" :filename "invoice.pdf"}]
            [])})

(deftest candidates-span-pages-and-queries-without-duplicates-test
  (testing "every query is read page by page, and one message found twice is one candidate"
    (let [searched (atom [])
          mail (scripted-mail/mail-provider
                {:search (fn [terms page-token]
                           (swap! searched conj [terms page-token])
                           (case [terms page-token]
                             [["subject:nfe"] nil] {:envelopes [{:id "1"}] :next-page "2" :gaps []}
                             [["subject:nfe"] "2"] {:envelopes [{:id "2"}] :next-page nil :gaps []}
                             [["body:danfe"] nil] {:envelopes [{:id "1"}] :next-page nil :gaps []}))
                 :read invoice-read})
          collected (mail-reader/fiscal-candidates! [mail] ["subject:nfe" "body:danfe"] 100)]
      (is (match? {:candidates [{:message {:envelope-id "1" :message-id "rfc-1" :subject "DANFE"}}]
                   :errors []
                   :coverage []}
                  collected))
      (is (= [[["subject:nfe"] nil] [["subject:nfe"] "2"] [["body:danfe"] nil]] @searched)))))

(deftest candidate-reads-attachments-from-its-own-provider-test
  (testing "a candidate's attachment bytes come from the provider that listed it"
    (let [mail (scripted-mail/mail-provider
                {:envelopes [{:id "1"}]
                 :read invoice-read
                 :attachment (fn [envelope attachment] (.getBytes (str (:id envelope) "/" (:id attachment))))})
          candidate (first (:candidates (mail-reader/fiscal-candidates! [mail] ["subject:nfe"] 100)))]
      (is (= "1/5" (String. ^bytes (mail-reader/attachment-bytes! candidate {:id "5"})))))))

(deftest failures-and-caps-stay-visible-test
  (testing "a failed query is an error naming the query; a reached cap is coverage"
    (let [mail (scripted-mail/mail-provider
                {:search (fn [terms _]
                           (if (= ["body:nfe"] terms)
                             (throw (ex-info "Mail command timed out" {}))
                             {:envelopes [{:id "1"} {:id "2"}] :next-page "2" :gaps []}))
                 :read invoice-read})]
      (is (match? {:candidates [{:message {:envelope-id "1"}}]
                   :errors [{:provider :scripted :query "body:nfe" :gap :search-failed
                             :error "Mail command timed out"}]
                   :coverage [{:provider :scripted :query "subject:nfe" :gap :envelope-cap-reached}]}
                  (mail-reader/fiscal-candidates! [mail] ["subject:nfe" "body:nfe"] 2))))))
