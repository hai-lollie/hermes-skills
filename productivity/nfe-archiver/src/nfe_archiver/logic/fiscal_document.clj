(ns nfe-archiver.logic.fiscal-document
  (:require [clojure.string :as str]))

(defn archive-path
  "Build the Proton Drive path for one named fiscal document."
  [archive-root {:keys [issued-on service-on recipient-id category friendly-name]}]
  (let [month-names ["Jan" "Fev" "Mar" "Abr" "Mai" "Jun" "Jul" "Ago" "Set" "Out" "Nov" "Dez"]
        date-label (when service-on
                     (str (nth month-names (dec (parse-long (subs service-on 5 7))))
                          (subs service-on 8 10) "-"))]
    (str/join "/" [archive-root (subs issued-on 0 4) (name category)
                   (str recipient-id "-" date-label friendly-name "-nfe.pdf")])))
