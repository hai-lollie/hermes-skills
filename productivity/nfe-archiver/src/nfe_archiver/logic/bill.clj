(ns nfe-archiver.logic.bill
  "Recurring bills without an access key, filed by the rule configured for their sender."
  (:require [clojure.string :as str]
            [nfe-archiver.logic.fiscal-document :as fiscal-document])
  (:import [java.security MessageDigest]
           [java.time Instant ZoneId]))

(defn sender-rule
  "The entry of a domain-keyed map for this sender's most specific domain."
  [rules sender]
  (let [{:keys [email]} (if (sequential? sender) (first sender) sender)
        host (some-> email (str/split #"@") second str/lower-case)]
    (some #(get rules %)
          (take-while some? (iterate #(second (str/split % #"\." 2)) host)))))

(def ^:private payment-request
  "Wording that asks the reader to pay, without which a due date is not a bill."
  (re-pattern (str "(?iu)total a pagar|valor a pagar|total d(a|esta) fatura|d[éeÉ]bito autom[áaÁ]tico"
                   "|boleto|linha digit[áaÁ]vel|c[óoÓ]digo de barras|valor do documento"
                   "|pagamento m[íiÍ]nimo")))

(defn bill-like?
  "True when the text states a due date and asks for payment."
  [pdf-text]
  (boolean (and (re-find #"(?is)vencimento.*?\d{2}[./]\d{2}[./]\d{4}" (str pdf-text))
                (re-find payment-request (str pdf-text)))))

(defn bill-id?
  "True for an identifier that read-bill made."
  [fiscal-id]
  (str/starts-with? (str fiscal-id) "bill-"))

(defn excluded?
  "True when the document or its subject names something that is never filed."
  [pdf-text subject exclusions]
  (fiscal-document/mentions-any? (str subject " " pdf-text) exclusions))

(defn- bill-identity
  "A stable identifier for one bill, from its text regardless of spacing."
  [pdf-text]
  (let [plain (str/trim (str/replace pdf-text #"\s+" " "))
        digest (.digest (MessageDigest/getInstance "SHA-256") (.getBytes plain "UTF-8"))]
    (str "bill-" (subs (format "%064x" (BigInteger. 1 digest)) 0 32))))

(defn- folder-name
  "A rule value that is safe as one folder or file-name part, else a refusal."
  [value]
  (when-not (re-matches #"[a-z0-9]+(-[a-z0-9]+)*" (str value))
    (throw (ex-info "A bill rule needs a :company and :category of lowercase words and hyphens"
                    {:reason :invalid-bill-rule})))
  value)

(defn rule-placement
  "The category and file name a sender rule gives any of its documents."
  [{:keys [company category]}]
  {:category (keyword (folder-name category))
   :friendly-name (folder-name company)})

(defn- arrival-day
  "The day in Brazil a mail arrived, from its ISO-8601 instant; nil when unknown."
  [arrived-at]
  (when arrived-at
    (str (.toLocalDate (.atZone (Instant/parse arrived-at) (ZoneId/of "America/Sao_Paulo"))))))

(defn read-bill
  "Read one bill: its arrival day, holder and the placement its sender rule gives."
  [pdf-text rule owner-tax-id arrived-at]
  (let [placement (rule-placement rule)
        issued-on (arrival-day arrived-at)
        cpfs (distinct (re-seq #"(?<!\d)\d{3}\.\d{3}\.\d{3}-\d{2}(?!\d)" pdf-text))
        holder (if (= 1 (count cpfs)) (first cpfs) owner-tax-id)]
    (when (and (bill-like? pdf-text) issued-on holder)
      (merge placement
             {:fiscal-id (bill-identity pdf-text)
              :issued-on issued-on
              :recipient-id (str/replace holder #"\D" "")}))))
