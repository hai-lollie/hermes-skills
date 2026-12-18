(ns email-reader.plugin.process
  (:require [babashka.process :as process]
            [clojure.string :as str])
  (:import [java.io File]))

(def ^:private stop-grace-ms
  "How long a timed-out process group may take to stop on TERM before it is killed."
  1000)

(defn- private-session
  "Start Linux commands in their own session so a timeout can stop the whole group."
  [argv]
  (if (and (str/starts-with? (str/lower-case (System/getProperty "os.name")) "linux")
           (.isFile (File. "/usr/bin/setsid"))
           (.isFile (File. "/usr/bin/kill")))
    {:argv (into ["setsid"] argv) :group? true}
    {:argv argv :group? false}))

(defn- signal-group!
  "Send a signal to a process group and answer true when the group still had members."
  [signal group-id]
  (zero? (:exit (deref (process/process {:out :string :err :string} "/usr/bin/kill" (str "-" signal) "--" (str "-" group-id))
                       1000 {:exit 1}))))

(defn- group-probe!
  "Whether the process group still has members: :present, :absent or :unanswered."
  [group-id wait-ms]
  (let [probe (process/process {:out :string :err :string} "/usr/bin/kill" "-0" "--" (str "-" group-id))
        result (deref probe wait-ms nil)]
    (cond
      (nil? result) (do (process/destroy-tree probe) :unanswered)
      (zero? (:exit result)) :present
      :else :absent)))

(defn- stop-group!
  "Ask the process group to stop, then kill whatever remains after a short grace period."
  [group-id]
  (when (signal-group! "TERM" group-id)
    (let [grace-deadline (+ (System/nanoTime) (* stop-grace-ms 1000000))]
      (loop []
        (cond
          (= :absent (group-probe! group-id 1000)) nil
          (< (System/nanoTime) grace-deadline) (do (Thread/sleep 50) (recur))
          :else (signal-group! "KILL" group-id))))))

(defn- group-finished?
  "Wait until the group is confirmed empty within the deadline, else answer false."
  [group-id deadline]
  (let [remaining-ms #(long (/ (- deadline (System/nanoTime)) 1000000))]
    (loop []
      (let [budget (remaining-ms)]
        (cond
          (<= budget 0) false
          (and (= :absent (group-probe! group-id (min 1000 budget))) (pos? (remaining-ms))) true
          (pos? (remaining-ms)) (do (Thread/sleep (max 1 (min 50 (remaining-ms)))) (recur))
          :else false)))))

(defn- stop-command!
  "Stop the command's process group and release its output readers."
  [child stdout stderr group-id]
  (try
    (when group-id
      (stop-group! group-id))
    (catch Exception _ nil)
    (finally
      (process/destroy-tree child {:force true})
      (.close (:out child))
      (.close (:err child))
      (future-cancel stdout)
      (future-cancel stderr)
      (deref child 5000 ::stopped)))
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
        group-empty? (fn []
                       (try
                         (group-finished? group-id deadline)
                         (catch Exception failure
                           (stop-command! child stdout stderr group-id)
                           (throw failure))))
        completed (deref child (remaining-ms) ::timeout)]
    (when (or (= ::timeout completed)
              (and group-id (not (group-empty?))))
      (timed-out!))
    (let [out (deref stdout (remaining-ms) ::timeout)
          err (deref stderr (remaining-ms) ::timeout)]
      (when (some #{::timeout} [out err])
        (timed-out!))
      (when-not (accepted-exits (:exit completed))
        (throw (ex-info "Mail command failed" {:exit (:exit completed) :stderr err :stdout out})))
      out)))
