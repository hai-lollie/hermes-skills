(ns email-reader.plugin.process
  (:require [babashka.process :as process]
            [clojure.string :as str])
  (:import [java.io File]))

(defn- private-session
  "Start Linux commands in their own session so a timeout can stop the whole group."
  [argv]
  (if (and (str/starts-with? (str/lower-case (System/getProperty "os.name")) "linux")
           (.isFile (File. "/usr/bin/setsid")))
    {:argv (into ["setsid"] argv) :group? true}
    {:argv argv :group? false}))

(defn- stop-command!
  "Stop the command's process group and release its output readers."
  [child stdout stderr group-id]
  (when group-id
    (deref (process/process {:out :string :err :string} "kill" "-TERM" (str "-" group-id))
           1000 ::stopped))
  (process/destroy-tree child {:force true})
  (.close (:out child))
  (.close (:err child))
  (future-cancel stdout)
  (future-cancel stderr)
  (deref child 5000 ::stopped)
  nil)

(defn command-output!
  "Run argv without a shell and answer its standard output within one deadline."
  [argv {:keys [timeout-ms accepted-exits] :or {accepted-exits #{0}}}]
  (let [deadline (+ (System/nanoTime) (* timeout-ms 1000000))
        session (private-session argv)
        child (apply process/process {:out :pipe :err :pipe} (:argv session))
        group-id (when (:group? session) (.pid (.toHandle (:proc child))))
        stdout (future (slurp (:out child)))
        stderr (future (slurp (:err child)))
        remaining-ms #(max 1 (long (/ (- deadline (System/nanoTime)) 1000000)))
        timed-out! (fn []
                     (stop-command! child stdout stderr group-id)
                     (throw (ex-info "Mail command timed out" {:timeout-ms timeout-ms})))
        completed (deref child (remaining-ms) ::timeout)]
    (when (= ::timeout completed)
      (timed-out!))
    (let [out (deref stdout (remaining-ms) ::timeout)
          err (deref stderr (remaining-ms) ::timeout)]
      (when (some #{::timeout} [out err])
        (timed-out!))
      (when-not (accepted-exits (:exit completed))
        (throw (ex-info "Mail command failed" {:exit (:exit completed) :stderr err})))
      out)))
