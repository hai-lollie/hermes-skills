(ns proton-drive.logic.process-group)

(defn group-gone?
  "Tell whether a pgrep probe confirmed that no process is left; errors and timeouts do not."
  [pgrep-outcome]
  (= 1 (:exit pgrep-outcome)))
