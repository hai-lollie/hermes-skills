(ns email-reader.config-flow-test
  (:require [clojure.java.io :as io]
            [email-reader.plugin.config :as config]
            [email-reader.plugin.provider :as provider]
            [email-reader.workspace :as workspace]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]]))

(defn- write-config!
  "Write public and local reader config in the workspace and answer the public file."
  [dir]
  (spit (io/file dir "config.edn")
        (pr-str {:providers {}
                 :himalaya {:command "himalaya" :timeout-ms 120000 :page-size 50}
                 :staging-dir "${HERMES_HOME}/email-reader/staging"}))
  (spit (io/file dir "config.local.edn")
        (pr-str {:providers {:proton {:type :himalaya :account "proton" :mailbox "All Mail"}}
                 :himalaya {:page-size 25}}))
  (str (io/file dir "config.edn")))

(defn- refusal
  "Run a call expected to fail and answer the failure message and data."
  [call]
  (try
    (call)
    ::answered
    (catch clojure.lang.ExceptionInfo failure
      [(ex-message failure) (ex-data failure)])))

(defflow local-config-overrides-public-defaults-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "local settings merge into nested public defaults and runtime paths expand"
             [dir (flow/get-state :workspace)
              settings (flow/invoke #(config/settings! (write-config! dir) "/synthetic/hermes"))]
             (match? {:providers {:proton {:type :himalaya :account "proton" :mailbox "All Mail"}}
                      :himalaya {:command "himalaya" :timeout-ms 120000 :page-size 25}
                      :staging-dir "/synthetic/hermes/email-reader/staging"}
                     settings)))

(defflow configured-provider-by-id-flow
  {:init workspace/workspace-state! :cleanup workspace/cleanup-workspace!}
  (flow/flow "a consumer names a provider id and receives its descriptor and implementation"
             [dir (flow/get-state :workspace)
              settings (flow/invoke #(config/settings! (write-config! dir) "/synthetic/hermes"))
              configured (flow/invoke #(config/configured-provider settings :proton))
              unknown (flow/invoke #(refusal (fn [] (config/configured-provider settings :gmail))))]
             (match? {:descriptor {:id :proton :mailbox "All Mail"}} configured)
             (match? true (satisfies? provider/MailProvider (:provider configured)))
             (match? ["Mail provider is not configured" {:provider :gmail}] unknown)))
