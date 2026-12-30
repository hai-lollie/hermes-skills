(ns firecrawl-web.plugin.api
  (:require [babashka.http-client :as http]
            [clojure.data.json :as json]
            [clojure.string :as str]
            [clojure.walk :as walk])
  (:import [java.io IOException]))

(def ^:private client
  "The connection to the provider; it follows no redirect, which would carry the key along."
  (delay (http/client (assoc http/default-client-opts :follow-redirects :never))))

(defn- answered!
  "Send one request with the key, refusing a provider that is away or late."
  [{:keys [api-url timeout-ms]} api-key {:keys [method path body]}]
  (try
    (http/request {:client @client
                   :method method
                   :uri (str api-url path)
                   :headers {"Authorization" (str "Bearer " api-key)
                             "Content-Type" "application/json"
                             "Accept" "application/json"}
                   :body (when body (json/write-str body))
                   :timeout timeout-ms
                   :throw false})
    (catch IOException _
      (throw (ex-info "The provider could not be reached in time" {:reason :provider-unreachable})))))

(defn- json-without-the-key
  "Read an answer as JSON and blank the key in it; nil when it is not a JSON object."
  [text api-key]
  (let [blanked #(str/replace % api-key "<api-key>")
        answer (try
                 (json/read-str (str text) :key-fn (comp keyword blanked))
                 (catch Exception _ nil))]
    (when (map? answer)
      (walk/postwalk #(if (string? %) (blanked %) %) answer))))

(defn- seconds-to-wait
  "The seconds the provider asks to wait; nil when it names no whole number."
  [{:keys [headers]}]
  (some-> (get headers "retry-after") str parse-long))

(defn- waited-answer!
  "Send a request, and once more after a rate limit whose wait is short enough."
  [{:keys [max-wait-ms] :as settings} {:keys [sleep!]} api-key request]
  (let [response (answered! settings api-key request)
        seconds (when (= 429 (:status response))
                  (seconds-to-wait response))]
    (if (and seconds (<= 0 seconds (quot max-wait-ms 1000)))
      (do (sleep! (* 1000 seconds))
          (answered! settings api-key request))
      response)))

(defn call!
  "Ask the provider for one thing and return its answer, refusing what it refuses."
  [settings effects api-key request]
  (let [{:keys [status body] :as response} (waited-answer! settings effects api-key request)
        answer (json-without-the-key body api-key)]
    (when (= 429 status)
      (throw (ex-info "The provider's rate limit is reached"
                      {:reason :rate-limited :retry-after-seconds (seconds-to-wait response)})))
    (when (= "THIRD_PARTY_DATA_TERMS_REQUIRED" (:code answer))
      (throw (ex-info "The owner of the account must accept this provider's terms first"
                      {:reason :terms-required :url (get-in answer [:requiresAction :url])})))
    (when-not (<= 200 status 299)
      (throw (ex-info "The provider refused the request"
                      {:reason :provider-refused :status status :message (:error answer)})))
    (when-not answer
      (throw (ex-info "The provider's answer could not be read" {:reason :unexpected-answer})))
    answer))
