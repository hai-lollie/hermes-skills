(ns nfe-archiver.plugin.download
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [nfe-archiver.logic.download :as document])
  (:import [java.net URI]
           [java.nio.file CopyOption Files StandardCopyOption]
           [java.nio.file.attribute FileAttribute]))

(defn- private-address?
  "Recognize addresses that must not be reached from untrusted email."
  [address]
  (document/private-address? address))

(defn- validate-download-url!
  "Validate and resolve one download destination before every request."
  [url {:keys [allow-http? allow-private? resolve-addresses!]}]
  (let [uri (URI. url)
        scheme (.getScheme uri)
        host (.getHost uri)
        resolver (or resolve-addresses! #(java.net.InetAddress/getAllByName %))]
    (when-not (or (= "https" scheme) (and allow-http? (= "http" scheme)))
      (throw (ex-info "Fiscal downloads require HTTPS" {:reason :invalid-download-url})))
    (when-not host
      (throw (ex-info "Fiscal download URL has no host" {:reason :invalid-download-url})))
    (let [addresses (vec (resolver host))]
      (when (empty? addresses)
        (throw (ex-info "Fiscal download host has no address" {:reason :invalid-download-url})))
      (when-not allow-private?
        (doseq [address addresses]
          (when (private-address? address)
            (throw (ex-info "Fiscal download targets a private address" {:reason :private-address})))))
      {:uri uri :addresses addresses})))

(defn- curl-resolve-rule
  "Build one curl address-pinning rule for the original host and port."
  [uri addresses]
  (let [port (if (= -1 (.getPort uri))
               (if (= "https" (.getScheme uri)) 443 80)
               (.getPort uri))
        pinned-addresses (map (fn [address]
                                (let [text (.getHostAddress address)]
                                  (if (str/includes? text ":") (str "[" text "]") text)))
                              addresses)]
    (str (.getHost uri) ":" port ":" (str/join "," pinned-addresses))))

(defn- response-header
  "Read one case-insensitive header from curl's response header file."
  [headers header-name]
  (some-> (last (re-seq (re-pattern (str "(?im)^" header-name ":[ \t]*([^\\r\\n]*)")) headers))
          second
          str/trim))

(defn- curl-response!
  "Fetch one response with curl pinned to already validated addresses."
  [uri addresses options]
  (let [max-bytes (:max-bytes options 20971520)
        read-timeout-ms (:read-timeout-ms options 30000)
        header-file (Files/createTempFile "nfe-headers" ".txt" (make-array FileAttribute 0))
        command ["curl" "--disable" "--silent" "--show-error" "--noproxy" "*"
                 "--connect-timeout" "15"
                 "--max-time" (str (/ (double read-timeout-ms) 1000.0))
                 "--max-filesize" (str max-bytes)
                 "--dump-header" (str header-file)
                 "--resolve" (curl-resolve-rule uri addresses)
                 (str uri)]]
    (try
      (let [process (-> (ProcessBuilder. ^java.util.List command)
                        (.redirectError java.lang.ProcessBuilder$Redirect/DISCARD)
                        .start)]
        (try
          (let [executor (java.util.concurrent.Executors/newSingleThreadExecutor)
                read-task (.submit executor ^java.util.concurrent.Callable
                                   (fn []
                                     (with-open [input (.getInputStream process)]
                                       (.readNBytes input (int (inc max-bytes))))))]
            (try
              (let [bytes (.get read-task read-timeout-ms java.util.concurrent.TimeUnit/MILLISECONDS)]
                (when (> (count bytes) max-bytes)
                  (throw (ex-info "Fiscal download exceeds the byte limit" {:reason :download-too-large})))
                (when-not (zero? (.waitFor process))
                  (throw (ex-info "Fiscal download failed" {:reason :download-failed})))
                (let [headers (slurp (.toFile header-file))
                      status (some-> (last (re-seq #"(?m)^HTTP/\S+\s+(\d{3})" headers)) second parse-long)]
                  (when-not status
                    (throw (ex-info "Fiscal response has no HTTP status" {:reason :download-failed})))
                  {:status status
                   :url (str uri)
                   :content-type (or (response-header headers "content-type") "")
                   :location (response-header headers "location")
                   :body bytes}))
              (catch java.util.concurrent.TimeoutException exception
                (.cancel read-task true)
                (.destroyForcibly process)
                (throw (ex-info "Fiscal download timed out" {:reason :download-timeout} exception)))
              (finally (.shutdownNow executor))))
          (finally
            (when (.isAlive process) (.destroyForcibly process)))))
      (finally (Files/deleteIfExists header-file)))))

(defn- fetch-response!
  "Fetch one bounded response without executing page scripts."
  [url options]
  (loop [current-url url redirects 0]
    (let [{:keys [uri addresses]} (validate-download-url! current-url options)
          response (if-let [request! (:request! options)]
                     (request! uri addresses)
                     (curl-response! uri addresses options))
          status (:status response)]
      (if (contains? #{301 302 303 307 308} status)
        (do
          (when (>= redirects 2)
            (throw (ex-info "Too many HTTP redirects" {:reason :too-many-redirects})))
          (let [location (:location response)]
            (when-not location
              (throw (ex-info "Redirect has no location" {:reason :download-failed})))
            (recur (str (.resolve uri location)) (inc redirects))))
        (do
          (when-not (= 200 status)
            (throw (ex-info "Fiscal download failed" {:reason :download-failed :status status})))
          response)))))

(defn save-pdf!
  "Write PDF bytes beside their destination and atomically publish them."
  [destination bytes]
  (let [target (.getAbsoluteFile (io/file destination))
        parent (.toPath (.getParentFile target))]
    (Files/createDirectories parent (make-array FileAttribute 0))
    (let [temporary (Files/createTempFile parent ".nfe-download" ".pdf" (make-array FileAttribute 0))]
      (try
        (Files/write temporary bytes (make-array java.nio.file.OpenOption 0))
        (Files/move temporary (.toPath target)
                    (into-array CopyOption [StandardCopyOption/REPLACE_EXISTING
                                            StandardCopyOption/ATOMIC_MOVE]))
        (finally (Files/deleteIfExists temporary))))
    {:kind :pdf :path (.getPath target)}))

(defn download-pdf!
  "Download a direct or iframe-linked fiscal PDF to a fixed destination."
  ([url destination] (download-pdf! url destination {}))
  ([url destination options]
   (loop [current-url url redirects 0]
     (let [{:keys [kind] :as outcome} (document/document-response
                                       (fetch-response! current-url options))]
       (case kind
         :pdf (save-pdf! destination (:bytes outcome))
         :pdf-link (if (< redirects 2)
                     (recur (:url outcome) (inc redirects))
                     (throw (ex-info "Too many fiscal PDF redirects" {:reason :too-many-redirects})))
         (throw (ex-info "Fiscal page has no direct PDF download" {:reason :unsupported-download})))))))
