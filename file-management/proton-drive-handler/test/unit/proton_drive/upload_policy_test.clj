(ns proton-drive.upload-policy-test
  (:require [clojure.test :refer [deftest is]]
            [proton-drive.logic.upload-policy :as upload-policy]))

(deftest override-false-ignores-an-existing-remote-file-test
  (is (= {:action :ignore :reason :override-disabled}
         (upload-policy/upload-decision
          {:remote-exists? true
           :override false
           :local-sha256 "local-hash"
           :remote-sha256 "remote-hash"}))))

(deftest override-true-ignores-identical-checksums-test
  (is (= {:action :ignore :reason :checksum-match}
         (upload-policy/upload-decision
          {:remote-exists? true
           :override true
           :local-sha256 "same-hash"
           :remote-sha256 "same-hash"}))))

(deftest override-true-requires-a-checksum-before-overwriting-test
  (is (= {:action :needs-review :reason :checksum-unavailable}
         (upload-policy/upload-decision
          {:remote-exists? true
           :override true
           :local-sha256 "local-hash"
           :remote-sha256 nil}))))

(deftest storage-is-allowed-for-new-or-different-content-test
  (is (= {:action :store}
         (upload-policy/upload-decision {:remote-exists? false :override false})))
  (is (= {:action :store}
         (upload-policy/upload-decision {:remote-exists? true
                                         :override true
                                         :local-sha256 "local-hash"
                                         :remote-sha256 "different-hash"}))))
