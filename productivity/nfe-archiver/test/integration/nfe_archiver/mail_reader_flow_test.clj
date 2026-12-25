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
  (testing "a failed query is an error and a reached cap is coverage, each by query number"
    (let [mail (scripted-mail/mail-provider
                {:search (fn [terms _]
                           (if (= ["body:nfe"] terms)
                             (throw (ex-info "Mail command timed out" {}))
                             {:envelopes [{:id "1"} {:id "2"}] :next-page "2" :gaps []}))
                 :read invoice-read})]
      (is (match? {:candidates [{:message {:envelope-id "1"}}]
                   :errors [{:provider :scripted :query-number 2 :gap :search-failed
                             :error "Mail command timed out"}]
                   :coverage [{:provider :scripted :query-number 1 :gap :envelope-cap-reached}]}
                  (mail-reader/fiscal-candidates! [mail] ["subject:nfe" "body:nfe"] 2))))))

(deftest listings-that-stop-early-are-errors-test
  (testing "only a reached cap is coverage; any other early stop left mail unread and is an error"
    (let [gaps-of (fn [mail]
                    (-> (mail-reader/fiscal-candidates! [(scripted-mail/mail-provider (assoc mail :read invoice-read))]
                                                        ["subject:nfe"] 500)
                        (select-keys [:errors :coverage])
                        (update-vals #(mapv :gap %))))
          one-page (fn [page] (fn [_ _] (merge {:envelopes [{:id "1"}] :next-page nil :gaps []} page)))
          endless-pages (fn [_ page-token]
                          {:envelopes [] :next-page (str page-token "+") :gaps []})]
      (is (match? {:repeated-token {:errors [:page-token-repeated] :coverage []}
                   :unsupported-pages {:errors [:pagination-unsupported] :coverage []}
                   :unfamiliar-gap {:errors [:gap-from-a-newer-reader] :coverage []}
                   :page-cap {:errors [] :coverage [:page-cap-reached]}}
                  {:repeated-token (gaps-of {:search (one-page {:next-page "2"})})
                   :unsupported-pages (gaps-of {:search (one-page {:next-page "2"}) :page-support? false})
                   :unfamiliar-gap (gaps-of {:search (one-page {:gaps [{:gap :gap-from-a-newer-reader}]})})
                   :page-cap (gaps-of {:search endless-pages})})))))

(deftest envelope-ids-are-scoped-to-their-provider-test
  (testing "two providers that both list envelope 1 without a Message-ID keep both candidates"
    (let [read-without-rfc-id (fn [envelope]
                                {:subject "DANFE" :from [{:email "loja@example.invalid"}]
                                 :parts [{:id "5" :role "attachment" :mime "application/pdf"}]
                                 :id (:id envelope)})
          first-mail (assoc-in (scripted-mail/mail-provider {:envelopes [{:id "1"}] :read read-without-rfc-id})
                               [:descriptor :id] :proton)
          second-mail (assoc-in (scripted-mail/mail-provider {:envelopes [{:id "1"}] :read read-without-rfc-id})
                                [:descriptor :id] :gmail)
          candidates (:candidates (mail-reader/fiscal-candidates! [first-mail second-mail] ["subject:nfe"] 100))]
      (is (= 2 (count candidates)))
      (is (= 2 (count (set (map #(get-in % [:message :message-id]) candidates)))))
      (is (every? string? (map #(get-in % [:message :message-id]) candidates)))))
  (testing "a real Message-ID seen through two providers is still one candidate"
    (let [read-with-rfc-id (fn [_] {:messageId "<same@example.invalid>" :subject "DANFE"
                                    :from [{:email "loja@example.invalid"}]
                                    :parts [{:id "5" :role "attachment" :mime "application/pdf"}]})
          first-mail (assoc-in (scripted-mail/mail-provider {:envelopes [{:id "1"}] :read read-with-rfc-id})
                               [:descriptor :id] :proton)
          second-mail (assoc-in (scripted-mail/mail-provider {:envelopes [{:id "9"}] :read read-with-rfc-id})
                                [:descriptor :id] :gmail)]
      (is (= 1 (count (:candidates (mail-reader/fiscal-candidates! [first-mail second-mail] ["subject:nfe"] 100))))))))
