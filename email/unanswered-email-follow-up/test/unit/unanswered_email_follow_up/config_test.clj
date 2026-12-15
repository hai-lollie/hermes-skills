(ns unanswered-email-follow-up.config-test
  (:require [clojure.test :refer [deftest is]]
            [unanswered-email-follow-up.plugin.config :as config]))

(deftest home-placeholders-expand-only-when-needed-test
  (is (= "/absolute/path"
         (config/expand-runtime-path "/absolute/path" {"HERMES_HOME" "/custom"})))
  (is (= "/custom/state.edn"
         (config/expand-runtime-path "${HERMES_HOME}/state.edn" {"HERMES_HOME" "/custom"})))
  (is (thrown? clojure.lang.ExceptionInfo
               (config/expand-runtime-path "${HOME}/state.edn" {})))
  (is (thrown? clojure.lang.ExceptionInfo
               (config/expand-runtime-path "${HERMES_HOME}/state.edn" {}))))
