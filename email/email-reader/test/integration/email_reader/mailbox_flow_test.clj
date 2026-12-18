(ns email-reader.mailbox-flow-test
  (:require [email-reader.plugin.mailbox :as mailbox]
            [email-reader.plugin.provider :as provider]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]]))

(defrecord ScriptedMailbox [pages reads searched read-ids]
  provider/MailProvider
  (envelope-page [_ query-terms page-token sort]
    (swap! searched conj [query-terms page-token sort])
    (let [page (get pages page-token)]
      (if (instance? Exception page) (throw page) page)))
  (read-message [_ envelope]
    (swap! read-ids conj (:id envelope))
    (let [message (get reads (:id envelope))]
      (if (instance? Exception message) (throw message) message)))
  (attachment-bytes [_ _ _] (byte-array 0))
  (page-support? [_] true))

(def ^:private descriptor {:id :proton :mailbox "All Mail"})

(defn- scripted
  "A provider answering scripted pages and reads, recording each search and read."
  [pages reads]
  (->ScriptedMailbox pages reads (atom []) (atom [])))

(defn- read-of
  "A minimal provider read for one envelope id."
  [id]
  {:id id :from [{:email "shop@example.invalid"}] :date "2026-12-01T12:00:00Z" :text (str "Body " id)})

(defn- scripted-pages
  "Envelopes 1, 2 on the first page and 3, 4, 5 on page 2."
  []
  {nil {:envelopes [{:id "1"} {:id "2"}] :next-page "2" :gaps []}
   "2" {:envelopes [{:id "3"} {:id "4"} {:id "5"}] :next-page nil :gaps []}})

(defflow collect-reads-every-envelope-flow
  (flow/flow "every listed envelope becomes one canonical message"
             [:let [mail (scripted {nil {:envelopes [{:id "1"}] :next-page "2" :gaps []}
                                    "2" {:envelopes [{:id "2"}] :next-page nil :gaps []}}
                                   {"1" (read-of "1") "2" (read-of "2")})]
              collected (flow/invoke #(mailbox/collect! mail descriptor {:query-terms ["subject:nfe"]
                                                                          :max-envelopes 500 :max-pages 100}))]
             (match? {:messages [{:provider :proton :envelope-id "1" :text "Body 1"}
                                 {:provider :proton :envelope-id "2" :text "Body 2"}]
                      :gaps []
                      :resume nil
                      :history-exhausted? true}
                     collected)
             (match? [[["subject:nfe"] nil :newest-first] [["subject:nfe"] "2" :newest-first]]
                     (flow/invoke #(deref (:searched mail))))))

(defflow collect-keeps-unreadable-messages-visible-flow
  (flow/flow "a failed read is a gap for its envelope and the other messages still arrive"
             [:let [mail (scripted {nil {:envelopes [{:id "1"} {:id "2"}] :next-page nil :gaps []}}
                                   {"1" (ex-info "Mail command timed out" {}) "2" (read-of "2")})]
              collected (flow/invoke #(mailbox/collect! mail descriptor {:query-terms []
                                                                          :max-envelopes 500 :max-pages 100}))]
             (match? {:messages [{:envelope-id "2"}]
                      :gaps [{:provider :proton :gap :message-unreadable :envelope-id "1"
                              :error "Mail command timed out"}]
                      :history-exhausted? true}
                     collected)))

(def ^:private failing-second-page
  "Two pages whose fourth envelope cannot be read; the fifth could be."
  (scripted-pages))

(defflow collect-stops-at-the-first-unreadable-message-when-asked-flow
  (flow/flow "reading stops at the failed message and resumes there; later envelopes stay unread"
             [:let [mail (scripted failing-second-page
                                   {"1" (read-of "1") "2" (read-of "2") "3" (read-of "3")
                                    "4" (ex-info "Mail command timed out" {}) "5" (read-of "5")})]
              collected (flow/invoke #(mailbox/collect! mail descriptor {:query-terms [] :max-envelopes 500
                                                                          :max-pages 100
                                                                          :stop-at-unreadable? true}))]
             (match? {:messages [{:envelope-id "1"} {:envelope-id "2"} {:envelope-id "3"}]
                      :gaps [{:provider :proton :gap :message-unreadable :envelope-id "4"
                              :error "Mail command timed out"}]
                      :resume {:page-token "2" :page-complete? false :after-envelope-id "3"}
                      :anchor-reached? false
                      :history-exhausted? false
                      :stopped-at-unreadable? true}
                     collected)
             (match? ["1" "2" "3" "4"] (flow/invoke #(deref (:read-ids mail))))))

(defflow collect-reads-on-past-a-failure-by-default-flow
  (flow/flow "without the option every envelope is read and no stop is reported"
             [:let [mail (scripted failing-second-page
                                   {"1" (read-of "1") "2" (read-of "2") "3" (read-of "3")
                                    "4" (ex-info "Mail command timed out" {}) "5" (read-of "5")})]
              collected (flow/invoke #(mailbox/collect! mail descriptor {:query-terms [] :max-envelopes 500
                                                                          :max-pages 100}))]
             (match? {:messages [{:envelope-id "1"} {:envelope-id "2"} {:envelope-id "3"} {:envelope-id "5"}]
                      :history-exhausted? true}
                     collected)
             (match? #{:messages :gaps :resume :anchor-reached? :history-exhausted?}
                     (flow/invoke #(set (keys collected))))))

(defflow collect-without-a-failure-is-unchanged-by-the-option-flow
  (flow/flow "a clean read with the option reports the usual end of history"
             [:let [mail (scripted failing-second-page
                                   {"1" (read-of "1") "2" (read-of "2") "3" (read-of "3")
                                    "4" (read-of "4") "5" (read-of "5")})]
              collected (flow/invoke #(mailbox/collect! mail descriptor {:query-terms [] :max-envelopes 500
                                                                          :max-pages 100
                                                                          :stop-at-unreadable? true}))]
             (match? {:messages [{:envelope-id "1"} {:envelope-id "2"} {:envelope-id "3"}
                                 {:envelope-id "4"} {:envelope-id "5"}]
                      :gaps []
                      :resume nil
                      :history-exhausted? true}
                     collected)
             (match? false (flow/invoke #(contains? collected :stopped-at-unreadable?)))))

(defflow collect-reports-a-failed-search-flow
  (flow/flow "a failed page keeps earlier messages and names the provider"
             [:let [mail (scripted {nil {:envelopes [{:id "1"}] :next-page "2" :gaps []}
                                    "2" (ex-info "Mail command failed" {:exit 1 :stderr "private detail"})}
                                   {"1" (read-of "1")})]
              collected (flow/invoke #(mailbox/collect! mail descriptor {:query-terms []
                                                                          :max-envelopes 500 :max-pages 100}))]
             (match? {:messages [{:envelope-id "1"}]
                      :gaps [{:provider :proton :gap :search-failed :error "Mail command failed"}]
                      :history-exhausted? false}
                     collected)))

(defflow collect-resumes-where-the-cap-stopped-flow
  (flow/flow "a resumed collection starts at the saved page and reports where to resume next"
             [:let [mail (scripted {"4" {:envelopes [{:id "6"} {:id "7"} {:id "8"}] :next-page "5" :gaps []}}
                                   {"7" (read-of "7")})]
              collected (flow/invoke #(mailbox/collect! mail descriptor {:query-terms [] :page-token "4"
                                                                          :after-envelope-id "6"
                                                                          :max-envelopes 1 :max-pages 100}))]
             (match? {:messages [{:envelope-id "7"}]
                      :gaps [{:provider :proton :gap :envelope-cap-reached}]
                      :resume {:page-token "4" :page-complete? false :after-envelope-id "7"}
                      :history-exhausted? false}
                     collected)))

(defflow collect-asks-for-the-requested-sort-flow
  (flow/flow "an oldest-first collection asks every page in that order"
             [:let [mail (scripted {nil {:envelopes [{:id "1"}] :next-page nil :gaps []}}
                                   {"1" (read-of "1")})]
              _ (flow/invoke #(mailbox/collect! mail descriptor {:query-terms [] :sort :oldest-first
                                                                  :max-envelopes 10 :max-pages 10}))]
             (match? [[[] nil :oldest-first]] (flow/invoke #(deref (:searched mail))))))

(defflow collect-resumes-after-a-message-id-flow
  (flow/flow "a collection resumed after a Message-ID reads only the envelopes after it"
             [:let [mail (scripted {"4" {:envelopes [{:id "1" :messageId "<one@example.invalid>"}
                                                     {:id "2" :messageId "<two@example.invalid>"}]
                                         :next-page nil :gaps []}}
                                   {"2" (read-of "2")})]
              collected (flow/invoke #(mailbox/collect! mail descriptor {:query-terms [] :page-token "4"
                                                                          :after-message-id "<one@example.invalid>"
                                                                          :max-envelopes 10 :max-pages 10}))]
             (match? {:messages [{:envelope-id "2"}] :gaps []} collected)))

(defflow collect-stops-before-the-last-processed-message-flow
  (flow/flow "an incremental collection reads only the mail newer than its stop anchor"
             [:let [mail (scripted {nil {:envelopes [{:id "9" :messageId "<nine@example.invalid>"}
                                                     {:id "8" :messageId "<eight@example.invalid>"}]
                                         :next-page "2" :gaps []}}
                                   {"9" (read-of "9")})]
              collected (flow/invoke #(mailbox/collect! mail descriptor {:query-terms []
                                                                          :until-message-id "<eight@example.invalid>"
                                                                          :max-envelopes 10 :max-pages 10}))]
             (match? {:messages [{:envelope-id "9"}] :gaps [] :anchor-reached? true} collected)
             (match? [[[] nil :newest-first]] (flow/invoke #(deref (:searched mail))))))

(def ^:private rejected-token
  "The failure a provider raises when it refuses a page token: it carries the marker."
  (ex-info "Mail command failed" {:exit 1 :stderr "" :page-token-rejected? true}))

(defflow collect-flags-a-rejected-page-token-flow
  (flow/flow "a later page refused for its token is flagged, so the consumer can restart at page one"
             [:let [mail (scripted {"5" rejected-token} {})]
              collected (flow/invoke #(mailbox/collect! mail descriptor {:query-terms [] :page-token "5"
                                                                          :max-envelopes 10 :max-pages 10}))]
             (match? {:gaps [{:gap :search-failed :page-token-rejected? true}]} collected)))

(defflow collect-never-flags-the-first-page-flow
  (flow/flow "the same failure on the first page is an ordinary failure: there was no token to reject"
             [:let [mail (scripted {nil rejected-token} {})]
              collected (flow/invoke #(mailbox/collect! mail descriptor {:query-terms []
                                                                          :max-envelopes 10 :max-pages 10}))]
             (match? false (contains? (first (:gaps collected)) :page-token-rejected?))))

(defflow collect-leaves-refusals-to-the-provider-flow
  (flow/flow "only the provider decides a refusal: unmarked stderr wording on a later page is an outage"
             [:let [mail (scripted {"5" (ex-info "Mail command failed" {:exit 1 :stderr "Error: invalid page token"})}
                                   {})]
              collected (flow/invoke #(mailbox/collect! mail descriptor {:query-terms [] :page-token "5"
                                                                          :max-envelopes 10 :max-pages 10}))]
             (match? false (contains? (first (:gaps collected)) :page-token-rejected?))))
