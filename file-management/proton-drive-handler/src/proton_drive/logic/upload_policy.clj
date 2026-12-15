(ns proton-drive.logic.upload-policy)

(defn upload-decision
  "Decide whether a local file should be stored at Proton Drive."
  [{:keys [remote-exists? override]}]
  (if (and remote-exists? (not override))
    {:action :ignore :reason :override-disabled}
    {:action :store}))
