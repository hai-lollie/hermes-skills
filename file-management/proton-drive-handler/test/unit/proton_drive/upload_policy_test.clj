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
