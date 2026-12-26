(ns proton-pass.plugin.managed-browser
  (:require [clojure.java.io :as io]
            [proton-pass.logic.managed-browser :as managed-browser]
            [proton-pass.plugin.devtools :as devtools])
  (:import [java.nio ByteOrder]
           [java.nio.file Files LinkOption Path]))

(defn current-user-id!
  "Read the numeric id of the user running this process."
  []
  (long (Files/getAttribute (Path/of "/proc/self" (make-array String 0)) "unix:uid" (make-array LinkOption 0))))

(defn- file-text!
  "Read a file; nil when it is missing or cannot be read."
  [file]
  (try
    (Files/readString (.toPath (io/file file)))
    (catch java.io.IOException _ nil)))

(defn- socket-tables!
  "Read the kernel's TCP socket tables; the IPv6 one is absent when IPv6 is off."
  []
  (str (Files/readString (Path/of "/proc/net/tcp" (make-array String 0)))
       (file-text! "/proc/net/tcp6")))

(defn- browser-not-found
  "The refusal when no managed browser of this user is running."
  []
  (ex-info "No running Hermes-managed browser was found" {:reason :browser-not-found}))

(defn- running?!
  "Tell whether this user's browser that wrote a port file still answers on its port."
  [user-id {:keys [endpoint port] :as published}]
  (and (= #{user-id} (managed-browser/loopback-listener-ids (socket-tables!) (ByteOrder/nativeOrder) port))
       (managed-browser/same-browser? published (devtools/browser-version! endpoint))))

(def ^:private profile-folders
  "Where Hermes keeps throwaway profiles, persistent ones and the copy of the user's own."
  ["cache/browser/chromium" "browser-data" "browser-profile"])

(defn running-browser!
  "Find the newest Hermes-managed Chromium of this user that is still running."
  [hermes-home user-id]
  (let [profiles (mapcat #(cons % (.listFiles %)) (map #(io/file hermes-home %) profile-folders))
        newest-first (sort-by #(- (.lastModified %)) (map #(io/file % "DevToolsActivePort") profiles))]
    (or (first (filter #(running?! user-id %)
                       (keep (comp managed-browser/published-browser file-text!) newest-first)))
        (throw (browser-not-found)))))

(defn- replaced?!
  "Tell whether the browser is gone; a check that cannot finish is noted on the failure."
  [user-id browser ^Exception failure]
  (try
    (not (running?! user-id browser))
    (catch Exception unfinished
      (.addSuppressed failure unfinished)
      false)))

(defn with-target!
  "Work on the target choose-target picks among the browser's own, rechecked before work."
  [hermes-home choose-target work]
  (let [user-id (current-user-id!)
        browser (running-browser! hermes-home user-id)
        working? (atom false)]
    (try
      (devtools/with-target! (:endpoint browser) #(managed-browser/own-page? browser %) choose-target
        (fn [cdp!]
          (when-not (running?! user-id browser)
            (throw (browser-not-found)))
          (reset! working? true)
          (work cdp!)))
      (catch Exception failure
        (throw (if (and (not @working?) (replaced?! user-id browser failure))
                 (browser-not-found)
                 failure))))))

(defn with-page!
  "Work on a page of the newest running browser, checked again before the work starts."
  [hermes-home page-url-matches? work]
  (with-target! hermes-home (partial devtools/matching-page page-url-matches?) work))
