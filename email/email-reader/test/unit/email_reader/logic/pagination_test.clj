(ns email-reader.logic.pagination-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [email-reader.logic.pagination :as pagination]
            [matcher-combinators.test]))

(def ^:private limits {:max-envelopes 500 :max-pages 100 :page-support? true})

(defn- envelopes
  "Synthetic envelopes with the given ids, in page order."
  [& ids]
  (mapv (fn [id] {:id id}) ids))

(deftest walk-reads-every-page-test
  (testing "pages are followed until the provider has no next page"
    (is (match? {:envelopes (envelopes "a" "b" "c")
                 :gaps []
                 :resume nil
                 :history-exhausted? true}
                (pagination/walk limits {nil {:envelopes (envelopes "a" "b") :next-page "2"}
                                         "2" {:envelopes (envelopes "c") :next-page nil}})))))

(deftest walk-starts-at-the-requested-page-test
  (testing "a resumed walk begins at the given page token"
    (is (match? {:envelopes (envelopes "e") :history-exhausted? true}
                (pagination/walk (assoc limits :page-token "5") {"5" {:envelopes (envelopes "e")}})))))

(deftest walk-envelope-cap-test
  (testing "a cap inside a page keeps the partial page and resumes at that page"
    (is (match? {:envelopes (envelopes "a" "b" "c")
                 :gaps [{:gap :envelope-cap-reached}]
                 :resume {:page-token "2" :page-complete? false :after-envelope-id "c"}
                 :history-exhausted? false}
                (pagination/walk (assoc limits :max-envelopes 3)
                                 {nil {:envelopes (envelopes "a" "b") :next-page "2"}
                                  "2" {:envelopes (envelopes "c" "d") :next-page "3"}}))))
  (testing "a cap on a page boundary resumes after that page's last envelope"
    (is (match? {:envelopes (envelopes "a" "b")
                 :gaps [{:gap :envelope-cap-reached}]
                 :resume {:page-token nil :page-complete? false :after-envelope-id "b"}
                 :history-exhausted? false}
                (pagination/walk (assoc limits :max-envelopes 2)
                                 {nil {:envelopes (envelopes "a" "b") :next-page "2"}}))))
  (testing "filling the cap on the last page is complete coverage"
    (is (match? {:envelopes (envelopes "a" "b") :gaps [] :resume nil :history-exhausted? true}
                (pagination/walk (assoc limits :max-envelopes 2)
                                 {nil {:envelopes (envelopes "a" "b") :next-page nil}})))))

(deftest walk-resumes-inside-a-page-test
  (testing "a resumed walk skips the envelopes read before the cap on its first page"
    (is (match? {:envelopes (envelopes "c" "d")
                 :gaps []
                 :resume nil
                 :history-exhausted? true}
                (pagination/walk (assoc limits :after-envelope-id "b")
                                 {nil {:envelopes (envelopes "a" "b" "c" "d") :next-page nil}}))))
  (testing "the first page of a resumed walk stops again at the cap and moves the anchor"
    (is (match? {:envelopes (envelopes "b")
                 :resume {:page-token nil :page-complete? false :after-envelope-id "b"}}
                (pagination/walk (assoc limits :after-envelope-id "a" :max-envelopes 1)
                                 {nil {:envelopes (envelopes "a" "b" "c") :next-page nil}}))))
  (testing "an anchor missing from its page keeps the whole page and reports the gap"
    (is (match? {:envelopes (envelopes "x" "y")
                 :gaps [{:gap :resume-anchor-missing :envelope-id "gone"}]
                 :history-exhausted? true}
                (pagination/walk (assoc limits :after-envelope-id "gone")
                                 {nil {:envelopes (envelopes "x" "y") :next-page nil}})))))

(defn- rfc-envelopes
  "Synthetic envelopes with provider ids and RFC Message-IDs, in page order."
  [& ids]
  (mapv (fn [id] {:id id :messageId (str "<" id "@example.invalid>")}) ids))

(deftest walk-resumes-after-an-rfc-message-id-test
  (testing "a walk resumed after a Message-ID skips that envelope and every one before it"
    (is (match? {:envelopes (rfc-envelopes "c" "d") :gaps [] :history-exhausted? true}
                (pagination/walk (assoc limits :page-token "4" :after-message-id "<b@example.invalid>")
                                 {"4" {:envelopes (rfc-envelopes "a" "b" "c" "d") :next-page nil}}))))
  (testing "the Message-ID anchor never matches a provider id"
    (is (match? {:envelopes (rfc-envelopes "a" "b")
                 :gaps [{:gap :resume-anchor-missing :message-id "b"}]}
                (pagination/walk (assoc limits :after-message-id "b")
                                 {nil {:envelopes (rfc-envelopes "a" "b") :next-page nil}}))))
  (testing "a zero budget echoes the Message-ID anchor it was given"
    (is (match? {:envelopes []
                 :resume {:page-token "4" :page-complete? false :after-message-id "<b@example.invalid>"}}
                (pagination/walk (assoc limits :page-token "4" :after-message-id "<b@example.invalid>" :max-envelopes 0)
                                 {})))))

(deftest walk-stop-anchor-at-or-before-the-resume-anchor-test
  (testing "a stop anchor that is also the Message-ID resume anchor means nothing new"
    (is (match? {:envelopes [] :gaps [] :anchor-reached? true}
                (pagination/walk (assoc limits :after-message-id "<a@example.invalid>"
                                        :until-message-id "<a@example.invalid>")
                                 {nil {:envelopes (rfc-envelopes "new" "a" "old") :next-page "2"}}))))
  (testing "a stop anchor before the provider-id resume anchor means nothing new"
    (is (match? {:envelopes [] :gaps [] :anchor-reached? true}
                (pagination/walk (assoc limits :after-envelope-id "a"
                                        :until-message-id "<s@example.invalid>")
                                 {nil {:envelopes (rfc-envelopes "new" "s" "a" "old") :next-page "2"}}))))
  (testing "a stop anchor after the resume anchor still keeps the envelopes between them"
    (is (match? {:envelopes (rfc-envelopes "b") :gaps [] :anchor-reached? true}
                (pagination/walk (assoc limits :after-message-id "<a@example.invalid>"
                                        :until-message-id "<c@example.invalid>")
                                 {nil {:envelopes (rfc-envelopes "a" "b" "c") :next-page "2"}}))))
  (testing "a stop Message-ID repeated after the resume anchor still stops at its first, earlier occurrence"
    (is (match? {:envelopes [] :gaps [] :anchor-reached? true}
                (pagination/walk (assoc limits :after-envelope-id "2" :until-message-id "<s@example.invalid>")
                                 {nil {:envelopes [{:id "1" :messageId "<s@example.invalid>"}
                                                   {:id "2" :messageId "<a@example.invalid>"}
                                                   {:id "3" :messageId "<b@example.invalid>"}
                                                   {:id "4" :messageId "<s@example.invalid>"}
                                                   {:id "5" :messageId "<c@example.invalid>"}]
                                       :next-page "2"}})))))

(deftest walk-stops-before-an-rfc-message-id-test
  (testing "a newest-first walk stops at the last processed message on any page, without a gap"
    (is (match? {:envelopes (rfc-envelopes "a" "b" "c")
                 :gaps []
                 :resume nil
                 :anchor-reached? true
                 :history-exhausted? false}
                (pagination/walk (assoc limits :until-message-id "<d@example.invalid>")
                                 {nil {:envelopes (rfc-envelopes "a" "b") :next-page "2"}
                                  "2" {:envelopes (rfc-envelopes "c" "d" "e") :next-page "3"}}))))
  (testing "an anchor at the top of the first page means nothing new"
    (is (match? {:envelopes [] :gaps [] :anchor-reached? true}
                (pagination/walk (assoc limits :until-message-id "<a@example.invalid>")
                                 {nil {:envelopes (rfc-envelopes "a" "b") :next-page "2"}}))))
  (testing "history that ends before the anchor reports the vanished anchor after reading every envelope"
    (is (match? {:envelopes (rfc-envelopes "a" "b")
                 :gaps [{:gap :stop-anchor-missing :message-id "<z@example.invalid>"}]
                 :anchor-reached? false
                 :history-exhausted? true}
                (pagination/walk (assoc limits :until-message-id "<z@example.invalid>")
                                 {nil {:envelopes (rfc-envelopes "a" "b") :next-page nil}}))))
  (testing "a cap before the anchor stops as a cap, with the anchor not yet reached"
    (is (match? {:envelopes (rfc-envelopes "a")
                 :gaps [{:gap :envelope-cap-reached}]
                 :anchor-reached? false}
                (pagination/walk (assoc limits :until-message-id "<c@example.invalid>" :max-envelopes 1)
                                 {nil {:envelopes (rfc-envelopes "a" "b" "c") :next-page nil}})))))

(deftest walk-cap-on-a-page-boundary-keeps-terminal-gaps-test
  (testing "a filled page whose next token repeats reports the repetition, not a resume"
    (is (match? {:envelopes (envelopes "a" "b")
                 :gaps [{:gap :page-token-repeated}]
                 :resume nil
                 :history-exhausted? false}
                (pagination/walk (assoc limits :max-envelopes 2 :page-token "2")
                                 {"2" {:envelopes (envelopes "a" "b") :next-page "2"}}))))
  (testing "a filled page from a provider without pagination reports it, not a resume"
    (is (match? {:gaps [{:gap :pagination-unsupported}] :resume nil}
                (pagination/walk (assoc limits :max-envelopes 1 :page-support? false)
                                 {nil {:envelopes (envelopes "a") :next-page "2"}})))))

(deftest walk-without-page-budget-test
  (testing "a zero page budget reads nothing and resumes where it was asked to start"
    (is (match? {:envelopes []
                 :gaps [{:gap :page-cap-reached}]
                 :resume {:page-token "4" :after-envelope-id "x"}
                 :history-exhausted? false}
                (pagination/walk (assoc limits :max-pages 0 :page-token "4" :after-envelope-id "x")
                                 (fn [_] (throw (ex-info "no lookup expected" {}))))))))

(deftest walk-resume-edge-cases-test
  (testing "a failed anchored lookup reports only the failure"
    (is (match? {:envelopes [] :gaps [{:gap :search-failed :error "provider timed out"}] :resume nil}
                (pagination/walk (assoc limits :page-token "4" :after-envelope-id "a")
                                 {"4" {:error "provider timed out"}}))))
  (testing "a zero envelope budget reads nothing and keeps the resume point"
    (is (match? {:envelopes []
                 :gaps [{:gap :envelope-cap-reached}]
                 :resume {:page-token "4" :page-complete? false :after-envelope-id "a"}
                 :history-exhausted? false}
                (pagination/walk (assoc limits :max-envelopes 0 :page-token "4" :after-envelope-id "a")
                                 (fn [_] (throw (ex-info "no lookup expected" {})))))))
  (testing "envelopes known only by Message-ID anchor the resume and the next walk"
    (is (match? {:resume {:page-token nil :page-complete? false :after-envelope-id "<b@example.invalid>"}}
                (pagination/walk (assoc limits :max-envelopes 2)
                                 {nil {:envelopes [{:messageId "<a@example.invalid>"}
                                                   {:message-id "<b@example.invalid>"}
                                                   {:messageId "<c@example.invalid>"}]}})))
    (is (match? {:envelopes [{:messageId "<c@example.invalid>"}] :gaps []}
                (pagination/walk (assoc limits :after-envelope-id "<b@example.invalid>")
                                 {nil {:envelopes [{:messageId "<a@example.invalid>"}
                                                   {:message-id "<b@example.invalid>"}
                                                   {:messageId "<c@example.invalid>"}]}}))))
  (testing "a cap on an envelope without any identity reports that the walk cannot resume"
    (is (match? {:envelopes [{:subject "no identity"}]
                 :gaps [{:gap :envelope-cap-reached} {:gap :resume-anchor-unavailable}]
                 :resume nil}
                (pagination/walk (assoc limits :max-envelopes 1)
                                 {nil {:envelopes [{:subject "no identity"} {:id "b"}]}})))))

(deftest walk-resumed-on-a-page-boundary-notices-shifted-pages-test
  (let [resume (:resume (pagination/walk (assoc limits :max-envelopes 3)
                                         {nil {:envelopes (envelopes "a") :next-page "2"}
                                          "2" {:envelopes (envelopes "b" "c") :next-page "3"}}))
        resumed (fn [pages] (pagination/walk (merge limits resume) pages))]
    (is (= {:page-token "2" :page-complete? false :after-envelope-id "c" :after-message-id nil} resume))
    (is (match? {:envelopes (envelopes "d" "e") :gaps [] :history-exhausted? true}
                (resumed {"2" {:envelopes (envelopes "b" "c") :next-page "3"}
                          "3" {:envelopes (envelopes "d" "e")}}))
        "nothing moved")
    (is (match? {:envelopes (envelopes "d" "e") :gaps [] :history-exhausted? true}
                (resumed {"2" {:envelopes (envelopes "c" "d") :next-page "3"}
                          "3" {:envelopes (envelopes "e")}}))
        "earlier mail was deleted, so d moved to the page already read")
    (is (match? {:gaps [{:gap :resume-anchor-missing :envelope-id "c"}]}
                (resumed {"2" {:envelopes (envelopes "e")}}))
        "the last envelope read is gone or moved, which the consumer can see")))

(deftest walk-resumed-under-a-page-cap-of-one-reads-one-page-past-a-finished-one-test
  (let [pages {nil {:envelopes (envelopes "a" "b") :next-page "2"}
               "2" {:envelopes (envelopes "c") :next-page "3"}
               "3" {:envelopes [] :next-page "4"}
               "4" {:envelopes (envelopes "d") :next-page nil}}
        run (fn [resume] (pagination/walk (merge (assoc limits :max-pages 1) resume) pages))
        runs (take 4 (rest (iterate (comp run :resume) {})))]
    (is (= [["a" "b"] ["c"] [] ["d"]] (map #(map :id (:envelopes %)) runs)))
    (is (= [{:page-token nil :page-complete? false :after-envelope-id "b" :after-message-id nil}
            {:page-token "2" :page-complete? false :after-envelope-id "c" :after-message-id nil}
            {:page-token "4" :page-complete? true :after-envelope-id nil :after-message-id nil}
            nil]
           (map :resume runs))
        "only a page without envelopes has no last one to remember")
    (is (= [false false false true] (map :history-exhausted? runs)))))

(deftest walk-never-anchors-on-an-id-the-listed-page-repeats-test
  (let [pages {nil {:envelopes (envelopes "a" "b" "a") :next-page "2"} "2" {:envelopes (envelopes "c")}}
        resumed (fn [page cap] (pagination/walk (assoc limits :max-envelopes cap :after-envelope-id "b") page))]
    (is (= {:page-token "2" :page-complete? true :after-envelope-id nil :after-message-id nil}
           (:resume (resumed pages 1)))
        "the repeat lies before the envelope this walk resumed after")
    (is (match? {:gaps [{:gap :envelope-cap-reached} {:gap :resume-anchor-ambiguous}] :resume nil}
                (resumed (assoc-in pages [nil :envelopes] (envelopes "a" "b" "a" "d")) 1)))
    (is (match? {:gaps [{:gap :envelope-cap-reached} {:gap :resume-anchor-ambiguous}] :resume nil}
                (pagination/walk (assoc limits :max-envelopes 1) {nil {:envelopes [{:id 1} {:id "1"} {:id "z"}]}}))
        "a number and its text are one ID, as when resuming")))

(deftest walk-resumed-by-both-ids-refuses-a-renumbered-envelope-test
  (let [resume {:after-envelope-id "2" :after-message-id "<b@example.invalid>"}
        resumed (fn [page] (pagination/walk (merge limits resume) {nil {:envelopes page}}))
        [b c d] (map #(hash-map :messageId (str "<" % "@example.invalid>")) ["b" "c" "d"])]
    (is (match? {:envelopes [{:id "3"}] :gaps []} (resumed [(assoc b :id "2") (assoc c :id "3")])))
    (is (match? {:envelopes [{:id "1"} {:id "2"} {:id "3"}] :gaps [{:gap :resume-anchor-missing :envelope-id "2"}]}
                (resumed [(assoc b :id "1") (assoc c :id "2") (assoc d :id "3")]))
        "the number now belongs to another message")
    (is (match? {:envelopes [{:id "3"}] :gaps []} (resumed [{:id "2"} {:id "3"}]))
        "a listing without Message-IDs can't contradict the number")))

(deftest walk-resumes-after-a-padded-id-that-was-stored-trimmed-test
  (doseq [[envelope other] [[{:id "1 "} {:id "2"}] [{:messageId " <a@example.invalid> "} {:id "2"}]]
          :let [pages {nil {:envelopes [envelope other]}}
                stored (-> (pagination/walk (assoc limits :max-envelopes 1) pages)
                           :resume
                           (update :after-envelope-id str/trim))]]
    (is (match? {:envelopes [other] :gaps []} (pagination/walk (merge limits stored) pages))))
  (is (match? {:gaps [{:gap :envelope-cap-reached} {:gap :resume-anchor-ambiguous}]}
              (pagination/walk (assoc limits :max-envelopes 1) {nil {:envelopes [{:id "1"} {:id "1 "} {:id "2"}]}}))
      "two IDs that would be stored alike are one ID"))

(deftest walk-hands-back-the-listed-message-id-of-its-last-envelope-test
  (doseq [[a b c] [["<a@example.invalid>" "<b@example.invalid>" "<c@example.invalid>"]
                   ["a" " b " "c"]
                   [6 7 8]]
          :let [pages {nil {:envelopes [{:id "1" :messageId a} {:id "2" :messageId b} {:id "3" :messageId c}]}}
                started {:after-message-id a :max-envelopes 1}
                resume (:resume (pagination/walk (merge limits started) pages))]]
    (is (= {:page-token nil :page-complete? false :after-envelope-id "2" :after-message-id b} resume))
    (doseq [stored [resume (update resume :after-message-id #(str/trim (str %)))]]
      (is (match? {:envelopes [{:id "3"}] :gaps [] :history-exhausted? true}
                  (pagination/walk (merge limits started stored) pages))
          "merged over the options that started the walk"))
    (is (= resume (:resume (pagination/stop-before-unreadable (pagination/walk limits pages) limits 2)))
        "also when the next read fails")))

(deftest walk-resumes-after-a-numeric-envelope-id-in-either-form-test
  (let [pages {nil {:envelopes [{:id 1} {:id 2} {:id 3}]}}]
    (doseq [anchor [2 "2"]]
      (is (match? {:envelopes [{:id 3}] :gaps []}
                  (pagination/walk (assoc limits :after-envelope-id anchor) pages))))))

(deftest walk-capped-on-a-full-page-without-an-id-resumes-at-the-next-page-test
  (doseq [page [[{:id "a"} {:subject "no identity"}] [{:id "a"} {:id "a"}]]]
    (is (match? {:gaps [{:gap :envelope-cap-reached}]
                 :resume {:page-token "2" :page-complete? true :after-envelope-id nil}}
                (pagination/walk (assoc limits :max-envelopes 2) {nil {:envelopes page :next-page "2"}})))))

(deftest walk-resume-identity-test
  (testing "a resume that finishes its page moves the earlier anchor"
    (let [pages {nil {:envelopes (envelopes "a" "b") :next-page "2"}
                 "2" {:envelopes (envelopes "c" "d") :next-page nil}}
          first-walk (pagination/walk (assoc limits :max-envelopes 1 :after-envelope-id "a") pages)]
      (is (= {:page-token nil :page-complete? false :after-envelope-id "b" :after-message-id nil}
             (:resume first-walk)))
      (is (match? {:envelopes (envelopes "c" "d") :gaps [] :history-exhausted? true}
                  (pagination/walk (merge (assoc limits :after-envelope-id "a") (:resume first-walk)) pages)))))
  (testing "a blank provider id falls back to the Message-ID"
    (is (match? {:resume {:after-envelope-id "<a@example.invalid>"}}
                (pagination/walk (assoc limits :max-envelopes 1)
                                 {nil {:envelopes [{:id "" :messageId "<a@example.invalid>"}
                                                   {:id "" :messageId "<b@example.invalid>"}]}}))))
  (testing "an anchor shared by two envelopes of the page cannot resume"
    (is (match? {:gaps [{:gap :envelope-cap-reached} {:gap :resume-anchor-ambiguous}]
                 :resume nil}
                (pagination/walk (assoc limits :max-envelopes 1)
                                 {nil {:envelopes [{:messageId "<same@example.invalid>"}
                                                   {:messageId "<same@example.invalid>"}
                                                   {:messageId "<c@example.invalid>"}]}})))))

(deftest walk-page-cap-test
  (testing "the page cap stops the walk and resumes after the last envelope read"
    (is (match? {:envelopes (envelopes "a" "b")
                 :gaps [{:gap :page-cap-reached}]
                 :resume {:page-token "2" :page-complete? false :after-envelope-id "b"}
                 :history-exhausted? false}
                (pagination/walk (assoc limits :max-pages 2)
                                 {nil {:envelopes (envelopes "a") :next-page "2"}
                                  "2" {:envelopes (envelopes "b") :next-page "3"}})))))

(deftest walk-repeated-page-token-test
  (testing "a provider that loops back to a read page stops with a visible gap"
    (is (match? {:envelopes (envelopes "a" "b")
                 :gaps [{:gap :page-token-repeated}]
                 :resume nil
                 :history-exhausted? false}
                (pagination/walk limits {nil {:envelopes (envelopes "a") :next-page "2"}
                                         "2" {:envelopes (envelopes "b") :next-page "2"}})))))

(deftest walk-unsupported-pagination-test
  (testing "a provider without page support reads one page and reports the gap"
    (is (match? {:envelopes (envelopes "a")
                 :gaps [{:gap :pagination-unsupported}]
                 :resume nil
                 :history-exhausted? false}
                (pagination/walk (assoc limits :page-support? false)
                                 {nil {:envelopes (envelopes "a") :next-page "2"}})))))

(deftest walk-search-failure-test
  (testing "a failed page keeps earlier pages and reports the failure"
    (is (match? {:envelopes (envelopes "a")
                 :gaps [{:gap :search-failed :error "provider timed out"}]
                 :resume nil
                 :history-exhausted? false}
                (pagination/walk limits {nil {:envelopes (envelopes "a") :next-page "2"}
                                         "2" {:error "provider timed out"}})))))

(deftest walk-keeps-page-gaps-test
  (testing "envelopes a page could not list stay visible without stopping the walk"
    (is (match? {:envelopes (envelopes "a" "b")
                 :gaps [{:gap :envelope-unreadable :envelope-id "x"}]
                 :history-exhausted? true}
                (pagination/walk limits {nil {:envelopes (envelopes "a") :next-page "2"
                                              :gaps [{:gap :envelope-unreadable :envelope-id "x"}]}
                                         "2" {:envelopes (envelopes "b")}})))))

(deftest walk-names-the-page-of-each-unlistable-envelope-test
  (testing "each page gap carries the token that listed its page, nil for the first page"
    (is (= [{:gap :envelope-unreadable :envelope-id nil :page-token nil}
            {:gap :envelope-unreadable :envelope-id "y" :page-token "2"}]
           (:gaps (pagination/walk limits {nil {:envelopes (envelopes "a") :next-page "2"
                                                :gaps [{:gap :envelope-unreadable :envelope-id nil}]}
                                           "2" {:envelopes (envelopes "b")
                                                :gaps [{:gap :envelope-unreadable :envelope-id "y"}]}}))))
    (is (= [{:gap :envelope-unreadable :envelope-id "z" :page-token "7"}]
           (:gaps (pagination/walk (assoc limits :page-token "7")
                                   {"7" {:envelopes (envelopes "c")
                                         :gaps [{:gap :envelope-unreadable :envelope-id "z"}]}}))))))

(def ^:private three-pages
  "Pages a, b | c, d, e with one ID-less skip | f, in listing order."
  {nil {:envelopes (envelopes "a" "b") :next-page "2"}
   "2" {:envelopes (envelopes "c" "d" "e") :next-page "3"
        :gaps [{:gap :envelope-unreadable :envelope-id nil}]}
   "3" {:envelopes (envelopes "f")}})

(defn- stop-at
  "Walk the pages, then stop before the envelope at index failed."
  [walk-limits pages failed]
  (pagination/stop-before-unreadable (pagination/walk walk-limits pages) walk-limits failed))

(deftest stop-mid-page-resumes-after-the-last-read-envelope-test
  (is (= {:envelopes (envelopes "a" "b" "c")
          :gaps [{:gap :envelope-unreadable :envelope-id nil :page-token "2"}]
          :resume {:page-token "2" :page-complete? false :after-envelope-id "c" :after-message-id nil}
          :anchor-reached? false
          :history-exhausted? false}
         (stop-at limits three-pages 3))))

(deftest stop-on-a-page-s-first-envelope-resumes-at-that-page-test
  (is (match? {:envelopes (envelopes "a" "b")
               :gaps [{:gap :envelope-unreadable :envelope-id nil :page-token "2"}]
               :resume {:page-token "2" :page-complete? true :after-envelope-id nil}
               :history-exhausted? false}
              (stop-at limits three-pages 2))))

(deftest stop-on-the-first-envelope-keeps-the-starting-point-test
  (is (match? {:envelopes [] :resume {:page-token "2" :page-complete? false :after-envelope-id "c"}}
              (stop-at (assoc limits :page-token "2" :after-envelope-id "c") three-pages 0)))
  (is (match? {:envelopes [] :resume {:page-token nil :page-complete? true}}
              (stop-at limits three-pages 0))))

(deftest stop-drops-the-gaps-of-pages-left-unread-and-keeps-blocking-ones-test
  (let [pages {nil {:envelopes (envelopes "a" "b") :next-page "2"}
               "2" {:envelopes (envelopes "c") :next-page "3"
                    :gaps [{:gap :envelope-unreadable :envelope-id "z"}]}
               "3" {:error "provider timed out"}}]
    (is (= {:envelopes (envelopes "a")
            :gaps [{:gap :search-failed :error "provider timed out"}]
            :resume {:page-token nil :page-complete? false :after-envelope-id "a" :after-message-id nil}
            :anchor-reached? false :history-exhausted? false}
           (stop-at limits pages 1))
        "a later page's search failure still blocks; its listed skips are left for the re-read")
    (is (= [] (:gaps (stop-at (assoc limits :max-envelopes 2) three-pages 1)))
        "a cap that ended the walk later no longer applies")
    (is (= [] (:gaps (stop-at (assoc limits :max-envelopes 4)
                              {nil {:envelopes (envelopes "a" "b") :next-page "2"}
                               "2" {:envelopes [{:id "c"} {:id "c"} {:id "e"}]}}
                              1)))
        "nor does a capped page's resume diagnosis")
    (is (= [{:gap :stop-anchor-missing :message-id "<gone@example.invalid>"}]
           (:gaps (stop-at (assoc limits :until-message-id "<gone@example.invalid>")
                           {nil {:envelopes (envelopes "a" "b")}} 1)))
        "a stop anchor missing from the whole listing stays visible")
    (is (= [{:gap :page-token-repeated}]
           (:gaps (stop-at limits {nil {:envelopes (envelopes "a" "b") :next-page "2"}
                                   "2" {:envelopes (envelopes "c") :next-page "2"}} 1))))))

(deftest stop-past-the-start-clears-the-rfc-start-anchor-test
  (testing "a resume after a read overrides the caller's RFC anchor, so the failed read is retried"
    (doseq [failed [2 3]
            :let [resume (:resume (stop-at limits three-pages failed))]]
      (is (contains? resume :after-message-id) (str "resume before index " failed))
      (is (nil? (:after-message-id resume)) (str "resume before index " failed)))))

(deftest stop-keeps-a-missing-resume-anchor-visible-test
  (is (match? {:envelopes (envelopes "a")
               :gaps [{:gap :resume-anchor-missing :envelope-id "gone"}]}
              (stop-at (assoc limits :after-envelope-id "gone") three-pages 1))))

(deftest stop-without-a-unique-anchor-keeps-the-starting-point-test
  (let [pages {nil {:envelopes [{:id "a"} {:id "a"} {:id "b"}]}}]
    (is (match? {:envelopes [] :resume {:page-token nil :page-complete? true}}
                (stop-at limits pages 2)))))

(deftest page-token-rejected-test
  (testing "stderr naming a bad, invalid, expired or rejected page token is a rejection"
    (is (true? (pagination/page-token-rejected? "Error: invalid page token")))
    (is (true? (pagination/page-token-rejected? "the page token was rejected by the server")))
    (is (true? (pagination/page-token-rejected? "EXPIRED PAGE TOKEN")))
    (is (true? (pagination/page-token-rejected? "page token is invalid"))))
  (testing "outages and other failures are not rejections"
    (is (false? (pagination/page-token-rejected? "IMAP server closed the connection")))
    (is (false? (pagination/page-token-rejected? "token refresh failed")))
    (is (false? (pagination/page-token-rejected? "Error: expired token for account")))
    (is (false? (pagination/page-token-rejected? "invalid token")))
    (is (false? (pagination/page-token-rejected? nil)))))

(deftest walk-keeps-page-token-rejection-evidence-test
  (testing "a failed page carrying rejection evidence keeps it in its gap"
    (is (match? {:envelopes []
                 :gaps [{:gap :search-failed :error "Mail command failed" :page-token-rejected? true}]}
                (pagination/walk (assoc limits :page-token "5")
                                 {"5" {:error "Mail command failed" :page-token-rejected? true}})))))
