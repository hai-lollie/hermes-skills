(ns nfe-archiver.logic.fiscal-document
  (:require [clojure.string :as str]))

(defn- index-of-ignoring-case
  "Find a label however the document capitalises it."
  [text label]
  (str/index-of (str/lower-case text) (str/lower-case label)))

(defn- text-after-label
  "Return text after a label, optionally ending at known section labels."
  ([text label]
   (text-after-label text label []))
  ([text label stop-labels]
   (when (and text label)
     (when-let [label-index (index-of-ignoring-case text label)]
       (let [remaining (subs text (+ label-index (count label)))
             stop-index (some->> stop-labels
                                 (keep #(index-of-ignoring-case remaining %))
                                 seq
                                 (apply min))]
         (if stop-index (subs remaining 0 stop-index) remaining))))))

(defn- match-after-label
  "Return the full field match after one label, before section boundaries."
  ([text label field-pattern]
   (match-after-label text label field-pattern []))
  ([text label field-pattern stop-labels]
   (when-let [remaining (text-after-label text label stop-labels)]
     (re-find field-pattern remaining))))

(defn- field-after-label
  "Read the first captured field after one label."
  ([text label field-pattern]
   (field-after-label text label field-pattern []))
  ([text label field-pattern stop-labels]
   (some-> (match-after-label text label field-pattern stop-labels) second)))

(defn- earliest-label
  "Select whichever known field label appears first in the text."
  [text labels]
  (some->> labels
           (keep (fn [label]
                   (when-let [index (index-of-ignoring-case text label)]
                     [index label])))
           (sort-by first)
           first
           second))

(def ^:private tax-id-pattern
  #"(\d{3}\.\d{3}\.\d{3}-\d{2}|\d{2}\.\d{3}\.\d{3}/\d{4}-\d{2})")

(def ^:private date-pattern
  #"(\d{2})/(\d{2})/(\d{4})")

(defn- key-fields
  "Read the issuer, invoice number and month that an access key or national ID encodes."
  [fiscal-id]
  (let [[issuer number month] (if (= 50 (count fiscal-id))
                                [[9 23] [23 36] [36 40]]
                                [[6 20] [25 34] [2 6]])
        field (fn [[start end]] (subs fiscal-id start end))
        known (fn [value] (when-not (re-matches #"0+" value) value))]
    {:issuer-id (known (field issuer))
     :number (some->> (known (field number)) parse-long (format "%06d"))
     :year-month (field month)}))

(defn- issue-date
  "Prefer a date in the key's own month, first after an emission label, then anywhere."
  [text year-month]
  (let [text (str/replace text #"(?iu)reemiss[ãa]o(\s+em)?[\s:]*(\d{2}/\d{2}/\d{4})?" "")
        iso (fn [[_ day month year]] (str/join "-" [year month day]))
        in-key-month (fn [candidate]
                       (->> (re-seq date-pattern (str candidate))
                            (filter (fn [[_ _ month year]] (= year-month (str (subs year 2) month))))
                            first))
        labelled (when-let [label (earliest-label text ["Data de emissão" "Data e Hora de Emissão"
                                                        "Data da emissão" "Data e hora da emissão"
                                                        "Emissão"])]
                   (text-after-label text label))]
    (some-> (or (in-key-month labelled)
                (in-key-month text)
                (some->> labelled (re-find date-pattern)))
            iso)))

(defn- only-cpf
  "The document's single CPF, when exactly one person is named in it."
  [text]
  (let [cpfs (distinct (re-seq #"(?<!\d)\d{3}\.\d{3}\.\d{3}-\d{2}(?!\d)" text))]
    (when (= 1 (count cpfs))
      (first cpfs))))

(defn- legal-name
  "The issuer's printed name, from a receipt stub or a service provider block."
  [pdf-text]
  (let [normalized (str/replace pdf-text #"\s+" " ")
        found (fn [pattern text] (second (re-find pattern (str text))))]
    (some-> (or (found #"(?i)recebemos d[eo]\s+(.{3,90}?)\s*,?\s+(?:os|as) (?:produtos|mercadorias)" normalized)
                (found #"(?m)^\d{2}\.\d{3}\.\d{3}/\d{4}-\d{2}[ \t]+[\d.\-]+[ \t]*\R(.{3,90})$"
                       (text-after-label pdf-text "PRESTADOR DE SERVIÇOS" ["TOMADOR DE SERVIÇOS"]))
                (found #"(?i)PRESTADOR DE SERVIÇOS.{0,200}?Raz[ãa]o Social:\s*([^:]{3,70}?)\s+(?:Endereço|CPF|Inscrição)"
                       normalized))
            str/trim)))

(defn- plain-words
  "Lowercase words of a text with accents removed, space separated and space padded."
  [text]
  (let [unaccented (-> (java.text.Normalizer/normalize (str text) java.text.Normalizer$Form/NFD)
                       (str/replace #"\p{M}" "")
                       str/lower-case)]
    (str " " (str/join " " (re-seq #"[a-z0-9]+" unaccented)) " ")))

(defn mentions-any?
  "True when a term appears as whole words; a trailing * matches a stem."
  [text terms]
  (let [words (plain-words text)
        mentions? (fn [term]
                    (let [stem? (str/ends-with? term "*")
                          phrase (plain-words term)
                          sought (if stem? (str/trimr phrase) phrase)]
                      (and (not (str/blank? phrase))
                           (or (str/includes? words sought)
                               (str/includes? words (str (str/trimr phrase) "s "))))))]
    (boolean (some mentions? terms))))

(def ^:private state-codes
  #{"11" "12" "13" "14" "15" "16" "17" "21" "22" "23" "24" "25" "26" "27" "28" "29" "31" "32" "33" "35"
    "41" "42" "43" "50" "51" "52" "53"})

(def ^:private fiscal-models
  #{"55" "57" "59" "62" "63" "65" "66" "67" "76"})

(defn- check-digit?
  "True when the last of 44 digits is the modulo 11 check of the other 43."
  [digits]
  (let [values (mapv #(Character/digit ^char % 10) digits)
        remainder (mod (reduce + (map * (rseq (pop values)) (cycle (range 2 10)))) 11)]
    (= (peek values) (if (< remainder 2) 0 (- 11 remainder)))))

(defn- shaped?
  "True when 44 digits name a real state, month and fiscal model."
  [digits]
  (boolean (and (state-codes (subs digits 0 2))
                (re-matches #"0[1-9]|1[0-2]" (subs digits 4 6))
                (fiscal-models (subs digits 20 22)))))

(defn- access-key
  "The first checked 44 digits shaped like a key, else the first when a label names one."
  [text]
  (let [candidates (->> (re-seq #"\d{44}|\d{4}(?: \d{4}){10}" text)
                        (map #(str/replace % " " ""))
                        (filter check-digit?))]
    (or (first (filter shaped? candidates))
        (when (re-find #"(?i)chave\s+de\s+acesso" text)
          (first candidates)))))

(defn read-fiscal-document
  "Read archive metadata from one fiscal document's extracted text."
  [pdf-text health-terms]
  (let [normalized (str/replace pdf-text #"\s+" " ")
        [_ national-id] (re-find #"Identificador Nacional:\s*(\d{50})" normalized)
        fiscal-id (or national-id (access-key normalized))
        encoded (some-> fiscal-id key-fields)
        danfe-issuer (field-after-label normalized "Inscrição Estadual" tax-id-pattern
                                        ["Destinatário/Remetente"])
        nfse-issuer (some-> (text-after-label normalized "PRESTADOR DE SERVIÇOS" ["TOMADOR DE SERVIÇOS"])
                            (field-after-label "CPF/CNPJ:" tax-id-pattern))
        danfe-recipient (some #(field-after-label normalized % tax-id-pattern
                                                  ["TRANSPORTADOR/" "TRANSPORTADOR /" "Itens da nota fiscal"])
                              ["Destinatário/Remetente" "Destinatário / Remetente"])
        nfse-recipient (some-> (text-after-label normalized "TOMADOR DE SERVIÇOS"
                                                 ["DISCRIMINAÇÃO" "Código do Serviço"])
                               (field-after-label "CPF/CNPJ:" tax-id-pattern))
        issuer-own? #(= (:issuer-id encoded) (str/replace % #"\D" ""))
        recipient (or (first (remove issuer-own? (keep identity [danfe-recipient nfse-recipient])))
                      (only-cpf normalized))
        issued-on (some->> encoded :year-month (issue-date normalized))
        issuer (or (some-> nfse-issuer (str/replace #"\D" ""))
                   (:issuer-id encoded)
                   (some-> danfe-issuer (str/replace #"\D" "")))
        issuer-name (legal-name pdf-text)
        category (if (mentions-any? normalized health-terms) :health :shopping)]
    (when (and fiscal-id recipient issued-on)
      (cond-> {:fiscal-id fiscal-id
               :issuer-id issuer
               :issued-on issued-on
               :recipient-id (str/replace recipient #"\D" "")
               :category category}
        (:number encoded) (assoc :number (:number encoded))
        issuer-name (assoc :legal-name issuer-name)))))

(defn archive-path
  "Build one fiscal document's path, from the drive root when no root is set."
  [archive-root {:keys [issued-on recipient-id category friendly-name number]}]
  (let [month-names ["Jan" "Fev" "Mar" "Abr" "Mai" "Jun" "Jul" "Ago" "Set" "Out" "Nov" "Dez"]
        file-parts [recipient-id "NFe" (nth month-names (dec (parse-long (subs issued-on 5 7))))
                    (subs issued-on 8 10) friendly-name number]]
    (str/join "/" (remove str/blank?
                          [archive-root (subs issued-on 0 4) (name category)
                           (str (str/join "-" (remove str/blank? file-parts)) "-nfe.pdf")]))))

(defn same-printed-content?
  "True when two renderings differ only in their print stamps."
  [pdf-text other-pdf-text]
  (let [unstamped #(-> %
                       (str/replace #"(?m)^\d{8}(?=u\d{14}\s*$)" "")
                       (str/replace #"(?iu)impresso em \d{2}/\d{2}/\d{4} [àa]s \d{2}:\d{2}(:\d{2})?" ""))]
    (= (unstamped pdf-text) (unstamped other-pdf-text))))
