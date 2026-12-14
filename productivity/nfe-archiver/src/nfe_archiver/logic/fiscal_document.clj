(ns nfe-archiver.logic.fiscal-document
  (:require [clojure.string :as str]))

(defn archive-path
  "Build the Proton Drive path for one named fiscal document."
  [archive-root {:keys [issued-on recipient-id category friendly-name]}]
  (str/join "/" [archive-root (subs issued-on 0 4) (name category)
                 (str recipient-id "-" friendly-name "-nfe.pdf")]))
