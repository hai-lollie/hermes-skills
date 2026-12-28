;; A synthetic mailbox that searches the way Proton Mail does over IMAP, at its strictest: one ASCII word finds the mail
;; holding it, while a quoted phrase or a word with other letters finds nothing and reports no gap.
;; usage: bb proton_mailbox.clj MAILS.json search QUERY-TERMS PAGE | read MESSAGE-ID
(require '[cheshire.core :as json]
         '[clojure.string :as str])

(defn- holds? [text word]
  (str/includes? (str/lower-case (str text)) (str/lower-case word)))

(defn- finds? [{:keys [subject text]} term]
  (let [[_ field word] (re-matches #"(?:(subject|body):)?([\x21-\x7e&&[^\"]]+)" term)]
    (and (some? word)
         (or (and (not= "body" field) (holds? subject word))
             (and (not= "subject" field) (holds? text word))))))

(defn- search-terms [query]
  (remove #(or (= "or" %) (str/starts-with? % "date:"))
          (re-seq #"\"[^\"]*\"|[^\s()]+" query)))

(let [[mails-file action argument] *command-line-args*
      mails (json/parse-string (slurp mails-file) true)]
  (println (json/generate-string
            (case action
              "search" {:envelopes (filterv (fn [mail] (some #(finds? mail %) (search-terms argument))) mails)}
              "read" (first (filter #(= argument (:id %)) mails))))))
