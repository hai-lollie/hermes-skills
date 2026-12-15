(ns proton-drive.logic.upload-policy)

(defn upload-decision
  "Decide whether a local file should be stored at Proton Drive."
  [{:keys [remote-exists? override local-sha256 remote-sha256]}]
  (cond
    (and remote-exists? override (or (nil? local-sha256) (nil? remote-sha256)))
    {:action :needs-review :reason :checksum-unavailable}
    (and remote-exists? override (= local-sha256 remote-sha256))
    {:action :ignore :reason :checksum-match}
    (and remote-exists? (not override))
    {:action :ignore :reason :override-disabled}
    :else
    {:action :store}))
