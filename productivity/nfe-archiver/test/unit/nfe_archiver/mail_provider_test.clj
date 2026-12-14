(ns nfe-archiver.mail-provider-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [nfe-archiver.plugin.himalaya :as himalaya]))

(deftest collect-candidates-paginates-deduplicates-and-filters-test
  (let [search! (fn [query page-token]
                  (case [query page-token]
                    ["nfe" nil] {:envelopes [{:id "1"}] :nextPage "2"}
                    ["nfe" "2"] {:envelopes [{:id "2"}] :nextPage nil}
                    ["danfe" nil] {:envelopes [{:id "1"}] :nextPage nil}))
        read! (fn [envelope]
                (assoc envelope
                       :messageId (str "rfc-" (:id envelope))
                       :subject (if (= "1" (:id envelope)) "DANFE" "Newsletter")
                       :parts (if (= "1" (:id envelope))
                                [{:id "5" :role "attachment" :mime "application/pdf" :filename "invoice.pdf"}]
                                [])))
        collected (himalaya/collect-candidates! {:search! search! :read! read!} ["nfe" "danfe"])]
    (is (match? {:messages [{:id "1" :message-id "rfc-1" :subject "DANFE"}]
                 :errors []}
                collected))))
