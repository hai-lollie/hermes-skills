(ns proton-pass.plugin.remote-browser
  (:require [clojure.string :as str]
            [proton-pass.logic.remote-browser :as remote-browser]
            [proton-pass.plugin.devtools :as devtools]
            [proton-pass.plugin.managed-browser :as managed-browser])
  (:import [java.io IOException]
           [java.nio ByteBuffer]
           [java.nio.charset CodingErrorAction StandardCharsets]
           [java.nio.file Files InvalidPathException LinkOption OpenOption Path StandardOpenOption]))

(defn- unreadable
  "The refusal for an address file that is missing, unreadable or not named by a path."
  []
  (ex-info "The remote browser's address file could not be read" {:reason :remote-browser-file-unreadable}))

(defn- not-private
  "The refusal for an address file, or its directory, that someone else can reach."
  []
  (ex-info "The remote browser's address file must be private to this user, in a directory only this user can write"
           {:reason :remote-browser-file-not-private}))

(defn- attributes!
  "Read a path's owner and mode, following links only when asked to."
  [^Path path follow-links?]
  (let [attributes (Files/readAttributes path "unix:uid,mode"
                                         ^"[Ljava.nio.file.LinkOption;"
                                         (into-array LinkOption (if follow-links? [] [LinkOption/NOFOLLOW_LINKS])))]
    {:uid (get attributes "uid") :mode (get attributes "mode")}))

(defn- limited-text!
  "Read a small UTF-8 file without following a link, refusing a larger or malformed one."
  [^Path path]
  (with-open [channel (Files/newByteChannel path (into-array OpenOption [StandardOpenOption/READ
                                                                         LinkOption/NOFOLLOW_LINKS]))]
    (let [buffer (ByteBuffer/allocate (inc remote-browser/address-file-limit))]
      (while (and (.hasRemaining buffer) (not (neg? (.read channel buffer)))))
      (when (remote-browser/oversized? (.position buffer))
        (throw (ex-info "The remote browser's address file is too large to hold one address"
                        {:reason :invalid-remote-browser})))
      (str (.decode (doto (.newDecoder StandardCharsets/UTF_8)
                      (.onMalformedInput CodingErrorAction/REPORT)
                      (.onUnmappableCharacter CodingErrorAction/REPORT))
                    (.flip buffer))))))

(defn- address-text!
  "Read an address file that is private to this user, refusing any other file."
  [address-file]
  (when-not (and (string? address-file) (not (str/blank? address-file)))
    (throw (unreadable)))
  (try
    (let [path (.toAbsolutePath (Path/of address-file (make-array String 0)))
          user-id (managed-browser/current-user-id!)]
      (when-not (and (remote-browser/private-file? (attributes! path false) user-id)
                     (remote-browser/private-directory? (attributes! (.getParent path) true) user-id))
        (throw (not-private)))
      (limited-text! path))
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
