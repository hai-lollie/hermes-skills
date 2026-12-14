(ns nfe-archiver.logic.fiscal-document
  (:require [clojure.string :as str]))

(defn read-fiscal-document
  "Read archive metadata from one fiscal document's extracted text."
  [pdf-text]
  (let [normalized (str/replace pdf-text #"\s+" " ")
        [_ access-key] (re-find #"(\d{4}(?: \d{4}){10})" normalized)
        [_ recipient-id] (re-find #"Destinatário/Remetente.*?(\d{3}\.\d{3}\.\d{3}-\d{2})" normalized)
        [_ day month year] (re-find #"Data de emissão.*?(\d{2})/(\d{2})/(\d{4})" normalized)]
    {:fiscal-id (str/replace access-key #"\D" "")
     :issued-on (str/join "-" [year month day])
     :recipient-id (str/replace recipient-id #"\D" "")
     :category :shopping}))

(defn archive-path
  "Build the Proton Drive path for one named fiscal document."
  [archive-root {:keys [issued-on service-on recipient-id category friendly-name]}]
  (let [month-names ["Jan" "Fev" "Mar" "Abr" "Mai" "Jun" "Jul" "Ago" "Set" "Out" "Nov" "Dez"]
        date-label (when service-on
                     (str (nth month-names (dec (parse-long (subs service-on 5 7))))
                          (subs service-on 8 10) "-"))]
    (str/join "/" [archive-root (subs issued-on 0 4) (name category)
                   (str recipient-id "-" date-label friendly-name "-nfe.pdf")])))
