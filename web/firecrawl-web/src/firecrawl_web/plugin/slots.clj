(ns firecrawl-web.plugin.slots
  (:require [babashka.fs :as fs]
            [firecrawl-web.logic.slots :as slots]
            [firecrawl-web.plugin.ledger :as ledger])
  (:import [java.io IOException]
           [java.nio.channels FileChannel]
           [java.nio.file OpenOption StandardOpenOption]))

(defn- allowed!
  "The pages the account may read at once, asked for once a day; nil when unknown."
  [{:keys [budget]} {:keys [now!]} ask!]
  (or (ledger/known-parallel! budget (now!))
      (try
        (when-let [most (:most (slots/parallel (ask! slots/request)))]
          (ledger/remember-parallel! budget most (now!))
          most)
        (catch clojure.lang.ExceptionInfo _ nil))))

(defn- taken-place!
  "Occupy one place and return what gives it back; nil when another job has it."
  [folder place]
  (let [channel (FileChannel/open (fs/path folder (str place ".lock"))
                                  (into-array OpenOption [StandardOpenOption/CREATE StandardOpenOption/WRITE]))
        lock (try
               (.tryLock channel)
               (catch IllegalStateException _ nil))]
    (if lock
      channel
      (.close channel))))

(defn- taken-places!
  "Occupy up to so many places, waiting while there is none."
  [folder usable wanted {:keys [max-wait-ms]} {:keys [sleep!]}]
  (loop [waited-ms 0]
    (let [places (into [] (comp (keep #(taken-place! folder %)) (take wanted)) (range usable))]
      (cond
        (seq places) places
        (<= max-wait-ms waited-ms) (throw (ex-info "Other jobs are reading as many pages as the account allows"
                                                   {:reason :no-free-slot :slots usable}))
        :else (do (sleep! slots/poll-ms)
                  (recur (+ waited-ms slots/poll-ms)))))))

(defn- folder!
  "The folder of the places, beside the ledger that all jobs share."
  [{:keys [ledger]}]
  (try
    (str (fs/create-dirs (fs/path (fs/parent ledger) "slots")))
    (catch IOException _
      (throw (ex-info "The places for pages cannot be shared" {:reason :ledger-unavailable})))))

(defn with-places!
  "Do something while holding places for some pages, and tell it how many it got."
  [{:keys [budget concurrency] :as settings} effects ask! pages action!]
  (let [usable (slots/usable concurrency (allowed! settings effects ask!))
        places (taken-places! (folder! budget) usable (slots/for-pages usable pages) concurrency effects)]
    (try
      (action! (count places))
      (finally
        (run! #(.close ^FileChannel %) places)))))
