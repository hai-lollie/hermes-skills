(ns unanswered-email-follow-up.locale-contract-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [unanswered-email-follow-up.logic.follow-up :as follow-up]))

(def ^:private shipped-locales
  (mapv #(edn/read-string (slurp %))
        ["src/unanswered_email_follow_up/en_us.edn"
         "src/unanswered_email_follow_up/pt_br.edn"]))

(deftest shipped-locales-cover-transactions-without-canned-commitments-test
  (doseq [locale shipped-locales]
    (is (seq (:transactional-subject-patterns locale)) (:locale locale))
    (is (nil? (:reply-suggestion locale)) (:locale locale)))
  (let [receipt {:message-id "receipt"
                 :thread-id "receipt-thread"
                 :direction :incoming
                 :sent-at "2026-12-01T12:00:00Z"
                 :subject "Payment Acknowledgment"
                 :from {:email "billing@example.com"}
                 :body "Questions? Contact us."}
        direct-question {:message-id "question"
                         :thread-id "question-thread"
                         :direction :incoming
                         :sent-at "2026-12-01T12:00:00Z"
                         :subject "Report question"
                         :from {:email "friend@example.com"}
                         :body "Could you send the report?"}]
    (is (empty? (follow-up/candidates shipped-locales [receipt] "2026-12-14T12:00:00Z")))
    (is (match? [{:language "en-US" :reply-suggestion nil}]
                (follow-up/candidates shipped-locales [direct-question]
                                      "2026-12-14T12:00:00Z")))))

(deftest shipped-locales-prefer-substantive-requests-over-social-questions-test
  (doseq [[index {:keys [body expected]}]
          (map-indexed vector [{:body "How are you? Could you review the report?"
                                :expected "Could you review the report?"}
                               {:body "Como você está? Poderia revisar o relatório?"
                                :expected "Poderia revisar o relatório?"}])]
    (let [message {:thread-id (str "social-" index)
                   :message-id (str "social-" index)
                   :direction :incoming
                   :sent-at "2026-12-01T12:00:00Z"
                   :subject "Report question"
                   :from {:email "friend@example.invalid"}
                   :body body}]
      (is (match? [{:summary expected}]
                  (follow-up/candidates shipped-locales [message] "2026-12-14T12:00:00Z"))
          body))))

(deftest bot-token-does-not-exclude-human-addresses-test
  (let [sender-message (fn [sender]
                         {:thread-id sender :message-id sender :direction :incoming
                          :sent-at "2026-12-01T12:00:00Z" :subject "Report question"
                          :from {:email sender} :body "Could you send the report?"})]
    (is (empty? (follow-up/candidates shipped-locales [(sender-message "bot@example.com")]
                                      "2026-12-14T12:00:00Z")))
    (is (= 1 (count (follow-up/candidates shipped-locales [(sender-message "abbott@example.com")]
                                          "2026-12-14T12:00:00Z"))))))

(deftest human-invoice-correction-is-not-a-transactional-receipt-test
  (let [message {:thread-id "invoice" :message-id "invoice" :direction :incoming
                 :sent-at "2026-12-01T12:00:00Z" :subject "Invoice correction"
                 :from {:email "friend@example.com"}
                 :body "Could you correct this invoice?"}]
    (is (= 1 (count (follow-up/candidates shipped-locales [message]
                                          "2026-12-14T12:00:00Z"))))))

(deftest generic-human-feedback-requests-remain-candidates-test
  (let [messages [{:thread-id "english-feedback"
                   :message-id "english-feedback"
                   :direction :incoming
                   :sent-at "2026-12-01T12:00:00Z"
                   :subject "Proposal"
                   :from {:email "friend@example.invalid"}
                   :body "Could you tell us what you think about the proposal?"}
                  {:thread-id "portuguese-feedback"
                   :message-id "portuguese-feedback"
                   :direction :incoming
                   :sent-at "2026-12-02T12:00:00Z"
                   :subject "Proposta"
                   :from {:email "amiga@example.invalid"}
                   :body "Como foi sua experiência com a proposta?"}]]
    (is (match? [{:language "en-US"
                  :summary "Could you tell us what you think about the proposal?"}
                 {:language "pt-BR"
                  :summary "Como foi sua experiência com a proposta?"}]
                (follow-up/candidates shipped-locales messages "2026-12-14T12:00:00Z")))))

(deftest portuguese-device-request-is-not-a-security-notification-test
  (let [human {:thread-id "device-request"
               :message-id "device-request"
               :direction :incoming
               :sent-at "2026-12-01T12:00:00Z"
               :subject "Preciso de um novo dispositivo"
               :from {:email "pessoa@example.invalid"}
               :body "Preciso de um novo dispositivo"}
        automated (assoc human
                         :thread-id "device-security"
                         :message-id "device-security"
                         :sent-at "2026-12-02T12:00:00Z"
                         :subject "Novo dispositivo detectado"
                         :body "Foi você? Revise seu acesso.")]
    (is (match? [{:language "pt-BR"
                  :subject "Preciso de um novo dispositivo"
                  :summary "Preciso de um novo dispositivo"}]
                (follow-up/candidates shipped-locales [human automated]
                                      "2026-12-14T12:00:00Z")))))

(deftest uppercase-portuguese-uses-unicode-aware-matching-test
  (let [message {:thread-id "uppercase" :message-id "uppercase" :direction :incoming
                 :sent-at "2026-12-01T12:00:00Z" :subject "PERGUNTA"
                 :from {:email "amiga@example.com"}
                 :body "OLÁ, AGUARDO RESPOSTA?"}
        automated (assoc message :body "NÃO RESPONDA. PODE ME ENVIAR?")]
    (is (match? [{:language "pt-BR"}]
                (follow-up/candidates shipped-locales [message] "2026-12-14T12:00:00Z")))
    (is (empty? (follow-up/candidates shipped-locales [automated] "2026-12-14T12:00:00Z")))))

(deftest portuguese-requests-without-question-marks-remain-candidates-test
  (let [bodies ["Poderiam me orientar, por gentileza."
                "Preciso da reemissão do diploma."
                "Fico no aguardo do retorno."
                "Alguma novidade sobre o processo."
                "Tem previsão para a reemissão."
                "Gostaria de orientação sobre o processo."]
        messages (map-indexed (fn [index body]
                                {:thread-id (str "portuguese-" index)
                                 :message-id (str "portuguese-" index)
                                 :direction :incoming
                                 :sent-at "2026-12-01T12:00:00Z"
                                 :subject "Reemissão de diploma"
                                 :from {:email "pessoa@example.com"}
                                 :body body})
                              bodies)]
    (is (match? (vec (repeat (count bodies) "pt-BR"))
                (mapv :language
                      (follow-up/candidates shipped-locales messages "2026-12-14T12:00:00Z"))))))

(deftest shipped-locales-detect-unpunctuated-interrogative-requests-test
  (let [messages (map-indexed
                  (fn [index body]
                    {:thread-id (str "unpunctuated-" index) :message-id (str "unpunctuated-" index)
                     :direction :incoming :sent-at "2026-12-01T12:00:00Z"
                     :subject "Report question" :from {:email "friend@example.invalid"}
                     :body body})
                  ["When will you send the report."
                   "Quando você enviará o relatório."])]
    (is (match? [{:language "en-US"} {:language "pt-BR"}]
                (follow-up/candidates shipped-locales messages "2026-12-14T12:00:00Z")))))

(deftest bilingual-transactional-security-and-review-messages-are-excluded-test
  (let [cases [{:subject "Use 903385 to change your account"
                :body "Are you changing your account info?"}
               {:subject "New sign-in detected"
                :body "Was this you? Please review."}
               {:subject "Leave a Review"
                :body "How did we do? Let us know."}
               {:subject "Pedido #11815 confirmado"
                :body "Dúvidas? Estamos à disposição."}
               {:subject "Seu código de login"
                :body "Não foi você? Revise sua conta."}
               {:subject "Queremos te ouvir!"
                :body "Como foi sua experiência? Por favor, deixe sua avaliação."}]]
    (doseq [[index {:keys [subject body]}] (map-indexed vector cases)]
      (let [message {:thread-id (str "automated-" index)
                     :message-id (str "automated-" index)
                     :direction :incoming
                     :sent-at "2026-12-01T12:00:00Z"
                     :subject subject
                     :from {:email "sender@example.com"}
                     :body body}]
        (is (empty? (follow-up/candidates shipped-locales [message] "2026-12-14T12:00:00Z"))
            subject)))))
