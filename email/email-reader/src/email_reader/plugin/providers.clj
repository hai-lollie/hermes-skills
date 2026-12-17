(ns email-reader.plugin.providers
  (:require [email-reader.plugin.command :as command]
            [email-reader.plugin.himalaya :as himalaya]
            [email-reader.plugin.staged :as staged]))

(def provider-types
  "Constructors for each provider :type, each taking a descriptor and the reader settings."
  {:himalaya himalaya/himalaya-provider
   :command command/command-provider
   :mcp staged/staged-provider})

(defn mail-provider
  "The provider a descriptor names, built by the constructor for its :type.
  Callers inject their own provider types with {:provider-types {type constructor}} in settings."
  [descriptor settings]
  (let [constructors (merge provider-types (:provider-types settings))
        construct (get constructors (:type descriptor))]
    (when-not construct
      (throw (ex-info "Unknown mail provider type" {:provider (:id descriptor) :type (:type descriptor)})))
    (construct descriptor settings)))
