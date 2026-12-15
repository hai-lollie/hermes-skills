(ns nfe-archiver.logic.fiscal-document
  (:require [clojure.string :as str]))

(defn- text-after-label
  "Return text after the first exact field label."
  [text label]
  (when (and text label)
    (when-let [label-index (str/index-of text label)]
      (subs text (+ label-index (count label))))))

(defn- match-after-label
  "Return the full field match after one label."
  [text label field-pattern]
  (when-let [remaining (text-after-label text label)]
    (re-find field-pattern remaining)))

(defn- field-after-label
  "Read the first captured field after one label."
  [text label field-pattern]
  (some-> (match-after-label text label field-pattern) second))

(defn read-fiscal-document
  "Read archive metadata from one fiscal document's extracted text."
  [pdf-text]
  (let [normalized (str/replace pdf-text #"\s+" " ")
        tax-id-pattern #"(\d{3}\.\d{3}\.\d{3}-\d{2}|\d{2}\.\d{3}\.\d{3}/\d{4}-\d{2})"
        cnpj-pattern #"(\d{2}\.\d{3}\.\d{3}/\d{4}-\d{2})"
        date-pattern #"(\d{2})/(\d{2})/(\d{4})"
        [_ access-key] (re-find #"(\d{44}|\d{4}(?: \d{4}){10})" normalized)
        [_ national-id] (re-find #"Identificador Nacional:\s*(\d{50})" normalized)
        danfe-issuer (field-after-label normalized "Inscrição Estadual" cnpj-pattern)
        nfse-issuer (some-> (text-after-label normalized "PRESTADOR DE SERVIÇOS")
                            (field-after-label "CPF/CNPJ:" cnpj-pattern))
        danfe-recipient (field-after-label normalized "Destinatário/Remetente" tax-id-pattern)
        nfse-recipient (some-> (text-after-label normalized "TOMADOR DE SERVIÇOS")
                               (field-after-label "CPF/CNPJ:" tax-id-pattern))
        [_ day month year] (or (match-after-label normalized "Data de emissão" date-pattern)
                               (match-after-label normalized "Data e Hora de Emissão" date-pattern))
        issued-on (when year (str/join "-" [year month day]))
        category (if (re-find #"(?i)consulta médica|serviços médicos|medicina e biomedicina|psiquiatr|psicoterap"
                              (str/lower-case normalized))
                   :health
                   :shopping)]
    (when (and (or access-key national-id) (or danfe-recipient nfse-recipient) issued-on)
      (cond-> {:fiscal-id (or national-id (str/replace access-key #"\D" ""))
               :issuer-id (some-> (or nfse-issuer danfe-issuer) (str/replace #"\D" ""))
               :issued-on issued-on
               :recipient-id (str/replace (or nfse-recipient danfe-recipient) #"\D" "")
               :category category}
        (= :health category) (assoc :service-on issued-on)))))

(defn archive-path
  "Build the Proton Drive path for one named fiscal document."
  [archive-root {:keys [issued-on service-on recipient-id category friendly-name]}]
  (let [month-names ["Jan" "Fev" "Mar" "Abr" "Mai" "Jun" "Jul" "Ago" "Set" "Out" "Nov" "Dez"]
        date-label (when service-on
                     (str (nth month-names (dec (parse-long (subs service-on 5 7))))
                          (subs service-on 8 10) "-"))]
    (str/join "/" [archive-root (subs issued-on 0 4) (name category)
                   (str recipient-id "-" date-label friendly-name "-nfe.pdf")])))
