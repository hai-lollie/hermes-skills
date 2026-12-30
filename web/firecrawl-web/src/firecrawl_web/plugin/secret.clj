(ns firecrawl-web.plugin.secret
  (:require [babashka.process :as process]
            [clojure.string :as str])
  (:import [java.io IOException]))

(defn- unavailable
  "The refusal for a key that could not be read; it repeats nothing the command printed."
  []
  (ex-info "The API key could not be read with the configured command" {:reason :api-key-unavailable}))

(defn api-key!
  "Run the configured command and return the first line it prints as the API key."
  [{:keys [api-key-command timeout-ms]}]
  (let [running (try
                  (process/process {:cmd api-key-command :in "" :out :string :err :string})
                  (catch IOException _
                    (throw (unavailable))))
        {:keys [exit out]} (deref running timeout-ms nil)]
    (when-not (= 0 exit)
      (process/destroy-tree running)
      (throw (unavailable)))
    (let [first-line (str/trim (str (first (str/split-lines out))))]
      (when (str/blank? first-line)
        (throw (unavailable)))
      first-line)))
