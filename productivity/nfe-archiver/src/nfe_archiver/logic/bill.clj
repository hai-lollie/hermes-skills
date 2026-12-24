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
                   "|pague (em qualquer|at[éeÉ] o vencimento|(a )?sua fatura)|pagamento m[íiÍ]nimo")))

(defn bill-like?
  "True when the text states a due date and asks for payment."
  [pdf-text]
  (let [text (str pdf-text)
        ;; "a definir", or an emission date written inline: after a sentence or with a colon
        borrowed #"(?ius)^[\s:]*a definir|([.!?;]\s.*?emiss[ãa]o[\s:]*|emiss[ãa]o\s*:\s*)$"]
    (boolean (and (re-find payment-request text)
                  (some (fn [[_ gap]] (not (re-find borrowed gap)))
                        (re-seq #"(?is)vencimento(?=(.{0,2000}?)\d{2}[./]\d{2}[./]\d{4})" text))))))

(defn bill-id?
  "True for an identifier that read-bill made."
  [fiscal-id]
  (str/starts-with? (str fiscal-id) "bill-"))

(def ^:private debit-statement
  "Wording that states a payment is on automatic debit, not that it could be."
  (re-pattern (str "(?iu)d[éeÉ]bito autom[áaÁ]tico (est[áaÁ] (ativado|ativo|programado|agendado)|programado|agendado)"
                   "|conta em d[éeÉ]bito autom[áaÁ]tico"
                   "|(ser[áaÁ]|vai ser) (debitad[ao]|pag[ao]) (automaticamente|(por|via|em|no) d[éeÉ]bito autom[áaÁ]tico)")))

(def ^:private offer-or-condition
  "Words before a statement that make it an offer or a condition."
  #"(?iu)(?<![\p{L}])(caso|se|cadastr\p{L}*|coloque|colocar|inclua|ative|deixe|quer)(?![\p{L}])[^.!?]{0,60}$")

(def ^:private about-another-bill
  "Words around a statement that make it about an earlier bill."
  #"(?iu)(?<![\p{L}])(anterior|anteriores|passad[oa]s?|[úUÚ]ltim[oa]s?)(?![\p{L}])")

(defn automatic-debit?
  "True when the text states this payment is on automatic debit."
  [text]
  (let [plain (str/replace (str text) #"\s+" " ")
        matcher (re-matcher debit-statement plain)]
    (loop []
      (if-not (.find matcher)
        false
        (let [before (subs plain 0 (.start matcher))
              sentence (str (re-find #"[^.!?]{0,60}$" before)
                            (re-find #"^[^.!?]{0,60}" (subs plain (.start matcher))))]
          (if (or (re-find offer-or-condition before)
                  (re-find about-another-bill sentence))
            (recur)
            true))))))

(defn excluded?
  "True when the text or subject names an exclusion, or the subject a paid one."
  [pdf-text subject exclusions subject-exclusions]
  (or (fiscal-document/mentions-any? (str subject " " pdf-text) exclusions)
      (fiscal-document/mentions-any? (str subject) subject-exclusions)))

(defn- bill-identity
  "A stable identifier for one company's bill, from its text regardless of spacing."
  [company pdf-text]
  (let [plain (str company "\n" (str/trim (str/replace pdf-text #"\s+" " ")))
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

(defn- printed-cpfs
  "Distinct CPF digits printed formatted, or bare after their label."
  [pdf-text]
  (->> (concat (re-seq #"(?<!\d)\d{3}\.\d{3}\.\d{3}-\d{2}(?!\d)" pdf-text)
               (map second (re-seq #"(?i)CPF(?:/CNPJ)?[\s:]*(\d{11})(?!\d)" pdf-text)))
       (map #(str/replace % #"\D" ""))
       distinct))

(defn read-bill
  "Read one bill: its arrival day, holder and the placement its sender rule gives."
  [pdf-text {:keys [company] :as rule} owner-tax-id arrived-at]
  (let [placement (rule-placement rule)
        issued-on (arrival-day arrived-at)
        cpfs (printed-cpfs pdf-text)
        holder (if (= 1 (count cpfs)) (first cpfs) owner-tax-id)]
    (when (and (bill-like? pdf-text) issued-on holder)
      (merge placement
             {:fiscal-id (bill-identity company pdf-text)
              :issued-on issued-on
              :recipient-id (str/replace holder #"\D" "")}))))
