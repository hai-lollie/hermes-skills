(ns nfe-archiver.plugin.destination
  (:require [nfe-archiver.logic.fiscal-document :as fiscal-document]))

(defprotocol Destination
  "Deliver and verify fiscal documents at one configured destination."
  (remote-path [handler document] "Return the destination-relative PDF path.")
  (upload-policy [handler] "Return duplicate-handling options for pending uploads.")
  (upload! [handler document] "Upload one pending document or request external delivery.")
  (verify! [handler evidence] "Verify one delivered document without assuming success."))

(defn delivery-status
  "Normalize a Proton action or status into a safe delivery status."
  [outcome]
  (let [status (or (:status outcome)
                   (case (:action outcome)
                     :browser-required :browser-required
                     :ignore (if (= :checksum-match (:reason outcome)) :uploaded :ignored)
                     :needs-review :needs-review
                     :store :uploaded
                     :needs-review))]
    (if (contains? #{:uploaded :browser-required :ignored :needs-review} status)
      status
      :needs-review)))

(defn- proton-upload!
  "Use an injected Proton upload or request the browser workflow."
  [upload-fn handler override document]
  (let [outcome (if upload-fn
                  (upload-fn document)
                  {:action :browser-required :handler handler
                   :remote-path (:remote-path document) :override override})]
    (assoc outcome :status (delivery-status outcome))))

(defn- proton-verify!
  "Use an injected verifier or require explicit browser confirmation."
  [verify-fn evidence]
  (if verify-fn
    (verify-fn evidence)
    {:verified (true? (:destination-confirmed evidence))
     :size (:size evidence)}))

(defrecord ProtonDriveDestination [root upload-fn verify-fn override]
  Destination
  (remote-path [_ document]
    (fiscal-document/archive-path root document))
  (upload-policy [_]
    {:override override})
  (upload! [_ document]
    (proton-upload! upload-fn :proton-drive override document))
  (verify! [_ evidence]
    (proton-verify! verify-fn evidence)))

(defrecord InjectedDestination [root upload-fn verify-fn]
  Destination
  (remote-path [_ document]
    (fiscal-document/archive-path root document))
  (upload-policy [_]
    {:override false})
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
      (let [{:keys [type root override]
             :or {type :proton-drive root "77_NFe" override false}} (:destination settings)]
        (case type
          :proton-drive (->ProtonDriveDestination root (:upload! options) (:verify! options) override)
          :injected (->InjectedDestination root (:upload! options) (:verify! options))
          (throw (ex-info "Unknown fiscal destination" {:reason :unknown-destination}))))))
