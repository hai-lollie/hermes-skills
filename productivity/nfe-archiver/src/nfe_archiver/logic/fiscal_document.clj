(ns nfe-archiver.logic.fiscal-document
  (:require [clojure.string :as str]))

(defn- text-after-label
  "Return text after a label, optionally ending at known section labels."
  ([text label]
   (text-after-label text label []))
  ([text label stop-labels]
   (when (and text label)
     (when-let [label-index (str/index-of text label)]
       (let [remaining (subs text (+ label-index (count label)))
             stop-index (some->> stop-labels
                                 (keep #(when-let [index (str/index-of remaining %)] index))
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
                   (when-let [index (str/index-of text label)]
                     [index label])))
           (sort-by first)
           first
           second))

(defn- health-service?
  "True when the document text mentions any configured health term."
  [text health-terms]
  (let [lower (str/lower-case text)]
    (boolean (some #(str/includes? lower (str/lower-case %))
                   (remove str/blank? health-terms)))))

(defn read-fiscal-document
  "Read archive metadata from one fiscal document's extracted text."
  [pdf-text health-terms]
  (let [normalized (str/replace pdf-text #"\s+" " ")
        tax-id-pattern #"(\d{3}\.\d{3}\.\d{3}-\d{2}|\d{2}\.\d{3}\.\d{3}/\d{4}-\d{2})"
        date-pattern #"(\d{2})/(\d{2})/(\d{4})"
        [_ access-key] (re-find #"(\d{44}|\d{4}(?: \d{4}){10})" normalized)
        [_ national-id] (re-find #"Identificador Nacional:\s*(\d{50})" normalized)
        danfe-issuer (field-after-label normalized "Inscrição Estadual" tax-id-pattern
                                        ["Destinatário/Remetente"])
        nfse-issuer (some-> (text-after-label normalized "PRESTADOR DE SERVIÇOS" ["TOMADOR DE SERVIÇOS"])
                            (field-after-label "CPF/CNPJ:" tax-id-pattern))
        danfe-recipient (field-after-label normalized "Destinatário/Remetente" tax-id-pattern
                                           ["TRANSPORTADOR/" "TRANSPORTADOR /" "Itens da nota fiscal"])
        nfse-recipient (some-> (text-after-label normalized "TOMADOR DE SERVIÇOS"
                                                 ["DISCRIMINAÇÃO" "Código do Serviço"])
                               (field-after-label "CPF/CNPJ:" tax-id-pattern))
        [_ day month year] (when-let [date-label (earliest-label normalized ["Data de emissão" "Data e Hora de Emissão"])]
                             (match-after-label normalized date-label date-pattern))
        issued-on (when year (str/join "-" [year month day]))
        category (if (health-service? normalized health-terms) :health :shopping)]
    (when (and (or access-key national-id) (or danfe-recipient nfse-recipient) issued-on)
      (cond-> {:fiscal-id (or national-id (str/replace access-key #"\D" ""))
               :issuer-id (some-> (or nfse-issuer danfe-issuer) (str/replace #"\D" ""))
               :issued-on issued-on
               :recipient-id (str/replace (or nfse-recipient danfe-recipient) #"\D" "")
               :category category}
        (= :health category) (assoc :service-on issued-on)))))

(defn archive-path
  "Build one fiscal document's path, from the drive root when no root is set."
  [archive-root {:keys [issued-on service-on recipient-id category friendly-name]}]
  (let [month-names ["Jan" "Fev" "Mar" "Abr" "Mai" "Jun" "Jul" "Ago" "Set" "Out" "Nov" "Dez"]
        date-label (when service-on
                     (str (nth month-names (dec (parse-long (subs service-on 5 7))))
                          (subs service-on 8 10) "-"))]
    (str/join "/" (remove str/blank?
                          [archive-root (subs issued-on 0 4) (name category)
                           (str recipient-id "-" date-label friendly-name "-nfe.pdf")]))))

(defn same-printed-content?
  "True when two renderings differ only in the date stamped before the issuer CNPJ."
  [pdf-text other-pdf-text]
  (let [unstamped #(str/replace % #"(?m)^\d{8}(?=u\d{14}\s*$)" "")]
    (= (unstamped pdf-text) (unstamped other-pdf-text))))
