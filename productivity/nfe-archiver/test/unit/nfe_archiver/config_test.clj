(ns nfe-archiver.config-test
  (:require [clojure.test :refer [deftest is]]
            [nfe-archiver.plugin.cli :as cli]))

(deftest relative-config-path-resolves-before-command-validation-test
  (is (= {:command :noop}
         (try
           (cli/main! {:command :noop :config "config.edn"})
           (catch clojure.lang.ExceptionInfo exception
             (ex-data exception))))))
