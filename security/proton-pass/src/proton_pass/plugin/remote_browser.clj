(ns proton-pass.plugin.remote-browser
  (:require [proton-pass.logic.remote-browser :as remote-browser]
            [proton-pass.plugin.devtools :as devtools]
            [proton-pass.plugin.managed-browser :as managed-browser])
  (:import [java.io IOException]
           [java.nio.file Files InvalidPathException LinkOption Path]))

(defn- unreadable
  "The refusal for an address file that is missing, unreadable or not named by a path."
  []
  (ex-info "The remote browser's address file could not be read" {:reason :remote-browser-file-unreadable}))

(defn- address-text!
  "Read an address file that is private to this user, refusing any other file."
  [address-file]
  (when-not (string? address-file)
    (throw (unreadable)))
  (try
    (let [path (Path/of address-file (make-array String 0))
          attributes (Files/readAttributes path "unix:uid,mode" (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))]
      (when-not (remote-browser/private-file? {:uid (get attributes "uid") :mode (get attributes "mode")}
                                              (managed-browser/current-user-id!))
        (throw (ex-info "The remote browser's address file must be private to this user"
                        {:reason :remote-browser-file-not-private})))
      (Files/readString path))
    (catch IOException _
      (throw (unreadable)))
    (catch InvalidPathException _
      (throw (unreadable)))))

(defn with-target!
  "Work on the target choose-target picks in the remote browser an address file names."
  [remote-settings address-file choose-target work]
  (let [hosts (when (map? remote-settings) (:hosts remote-settings))]
    (devtools/with-browser-target! (remote-browser/browser-address hosts (address-text! address-file))
      choose-target
      work)))
