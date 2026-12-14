(ns nfe-archiver.destination-test
  (:require [clojure.test :refer [deftest is]]
            [nfe-archiver.plugin.destination :as destination]))

(deftest proton-drive-root-is-configurable-test
  (let [handler (destination/destination-handler
                 {:destination {:type :proton-drive :root "CustomRoot"}} {})
        document {:issued-on "2026-12-14"
                  :recipient-id "00000000000"
                  :category :shopping
                  :friendly-name "MopShark"}]
    (is (= "CustomRoot/2026/shopping/00000000000-MopShark-nfe.pdf"
           (destination/remote-path handler document)))))
