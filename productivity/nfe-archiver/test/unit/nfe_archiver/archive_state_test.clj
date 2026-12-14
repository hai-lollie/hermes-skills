(ns nfe-archiver.archive-state-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [nfe-archiver.logic.archive :as archive]))

(deftest a-fiscal-document-has-one-pending-outbox-entry-test
  (let [document {:fiscal-id "00000000000000000000000000000000000000000000"
                  :local-path "/runtime/health.pdf"
                  :remote-path "Proton/NFe/2026/health/00000000000-Nov24-psiquiatra-nfe.pdf"
                  :sha256 "abc123"}
        state (archive/record-document {} document)]
    (is (match? {:pending {(:fiscal-id document) document}}
                (archive/record-document state document)))))
