(ns nfe-archiver.logic.fiscal-document
  (:require [clojure.string :as str]))

(defn read-fiscal-document
  "Read archive metadata from one fiscal document's extracted text."
  [pdf-text]
  (let [normalized (str/replace pdf-text #"\s+" " ")
        [_ access-key] (re-find #"(\d{44}|\d{4}(?: \d{4}){10})" normalized)
        [_ national-id] (re-find #"Identificador Nacional:\s*(\d{50})" normalized)
        [_ danfe-issuer] (re-find #"Inscrição Estadual\s+CNPJ / CPF.{0,160}?(\d{2}\.\d{3}\.\d{3}/\d{4}-\d{2})" normalized)
        [_ nfse-issuer] (re-find #"PRESTADOR DE SERVIÇOS\s+CPF/CNPJ:.{0,160}?(\d{2}\.\d{3}\.\d{3}/\d{4}-\d{2})" normalized)
        [_ danfe-recipient] (re-find #"Destinatário/Remetente.{0,160}?(\d{3}\.\d{3}\.\d{3}-\d{2}|\d{2}\.\d{3}\.\d{3}/\d{4}-\d{2})" normalized)
        [_ nfse-recipient] (re-find #"TOMADOR DE SERVIÇOS.{0,160}?CPF/CNPJ:.{0,160}?(\d{3}\.\d{3}\.\d{3}-\d{2}|\d{2}\.\d{3}\.\d{3}/\d{4}-\d{2})" normalized)
        [_ day month year] (re-find #"(?:Data de emissão|Data e Hora de Emissão).{0,160}?(\d{2})/(\d{2})/(\d{4})" normalized)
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
