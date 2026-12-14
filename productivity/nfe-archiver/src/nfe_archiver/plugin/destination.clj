(ns nfe-archiver.plugin.destination
  (:require [nfe-archiver.logic.fiscal-document :as fiscal-document]))

(defprotocol Destination
  "Deliver and verify fiscal documents at one configured destination."
  (remote-path [handler document] "Return the destination-relative PDF path.")
  (upload! [handler document] "Upload one pending document or request external delivery.")
  (verify! [handler evidence] "Verify one delivered document without assuming success."))

(defn- proton-upload!
  "Use an injected Proton upload or request the browser workflow."
  [upload-fn handler document]
  (if upload-fn
    (upload-fn document)
    {:status :browser-required :handler handler :remote-path (:remote-path document)}))

(defn- proton-verify!
  "Use an injected verifier or require explicit browser confirmation."
  [verify-fn evidence]
  (if verify-fn
    (verify-fn evidence)
    {:verified (true? (:destination-confirmed evidence))
     :size (:size evidence)}))

(defrecord ProtonDriveDestination [root upload-fn verify-fn]
  Destination
  (remote-path [_ document]
    (fiscal-document/archive-path root document))
  (upload! [_ document]
    (proton-upload! upload-fn :proton-drive document))
  (verify! [_ evidence]
    (proton-verify! verify-fn evidence)))

(defrecord InjectedDestination [root upload-fn verify-fn]
  Destination
  (remote-path [_ document]
    (fiscal-document/archive-path root document))
  (upload! [_ document]
    (when-not upload-fn
      (throw (ex-info "An injected destination requires upload-fn" {:reason :missing-upload})))
    (upload-fn document))
  (verify! [_ evidence]
    (when-not verify-fn
      (throw (ex-info "An injected destination requires verify-fn" {:reason :missing-verification})))
    (verify-fn evidence)))

(defn destination-handler
  "Choose Proton Drive by default or return an injected destination."
  [settings options]
  (or (:destination-handler options)
      (let [{:keys [type root]
             :or {type :proton-drive root "77_NFe"}} (:destination settings)]
        (case type
          :proton-drive (->ProtonDriveDestination root (:upload! options) (:verify! options))
          :injected (->InjectedDestination root (:upload! options) (:verify! options))
          (throw (ex-info "Unknown fiscal destination" {:reason :unknown-destination}))))))
