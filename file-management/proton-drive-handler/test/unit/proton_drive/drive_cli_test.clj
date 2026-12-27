(ns proton-drive.drive-cli-test
  (:require [clojure.test :refer [deftest is]]
            [proton-drive.logic.drive-cli :as drive-cli]))

(deftest an-upload-counts-only-when-files-moved-and-none-failed-test
  (is (= {:moved true :moved-without-failures true :nothing-reported false :nothing-moved false
          :only-failures false :partly-failed false}
         (update-vals {:moved {"transferredItems" 1}
                       :moved-without-failures {"transferredItems" 1 "failedItems" 0}
                       :nothing-reported nil
                       :nothing-moved {"failedItems" 0}
                       :only-failures {"transferredItems" 0 "failedItems" 1}
                       :partly-failed {"transferredItems" 1 "failedItems" 1}}
                      drive-cli/upload-transferred?))))
