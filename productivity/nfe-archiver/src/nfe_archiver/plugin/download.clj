(ns nfe-archiver.plugin.download
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [nfe-archiver.logic.download :as document])
  (:import [java.net URI]
           [java.net.http HttpClient HttpClient$Redirect HttpRequest HttpResponse$BodyHandlers]
           [java.nio.charset StandardCharsets]
           [java.nio.file CopyOption Files StandardCopyOption]
           [java.nio.file.attribute FileAttribute]
           [java.time Duration]))

(defn- private-address?
  "Recognize addresses that must not be reached from untrusted email."
  [address]
  (or (.isAnyLocalAddress address)
      (.isLoopbackAddress address)
      (.isLinkLocalAddress address)
      (.isSiteLocalAddress address)
      (.isMulticastAddress address)))

(defn- validate-download-url!
  "Validate scheme, host and resolved addresses before every request."
  [url {:keys [allow-http? allow-private?]}]
  (let [uri (URI. url)
        scheme (.getScheme uri)
        host (.getHost uri)]
    (when-not (or (= "https" scheme) (and allow-http? (= "http" scheme)))
      (throw (ex-info "Fiscal downloads require HTTPS" {:reason :invalid-download-url})))
    (when-not host
      (throw (ex-info "Fiscal download URL has no host" {:reason :invalid-download-url})))
    (when-not allow-private?
      (doseq [address (java.net.InetAddress/getAllByName host)]
        (when (private-address? address)
          (throw (ex-info "Fiscal download targets a private address" {:reason :private-address})))))
    uri))

(defn- fetch-response!
  "Fetch one bounded response without executing page scripts."
  [url {:keys [max-bytes] :or {max-bytes 20971520} :as options}]
  (loop [current-url url redirects 0]
    (let [uri (validate-download-url! current-url options)
          client (-> (HttpClient/newBuilder)
                     (.connectTimeout (Duration/ofSeconds 15))
                     (.followRedirects HttpClient$Redirect/NEVER)
                     .build)
          request (-> (HttpRequest/newBuilder uri)
                      (.timeout (Duration/ofSeconds 30))
                      (.header "User-Agent" "NFeArchiver/1.0")
                      .GET
                      .build)
          response (.send client request (HttpResponse$BodyHandlers/ofInputStream))
          status (.statusCode response)]
      (if (contains? #{301 302 303 307 308} status)
        (do
          (.close (.body response))
          (when (>= redirects 2)
            (throw (ex-info "Too many HTTP redirects" {:reason :too-many-redirects})))
          (let [location (-> response .headers (.firstValue "location") .orElseThrow)]
            (recur (str (.resolve (.uri response) location)) (inc redirects))))
        (do
          (when-not (= 200 status)
            (.close (.body response))
            (throw (ex-info "Fiscal download failed" {:reason :download-failed :status status})))
          (with-open [input (.body response)]
            (let [bytes (.readNBytes input (int (inc max-bytes)))
                  content-type (-> response .headers (.firstValue "content-type") (.orElse ""))]
              (when (> (count bytes) max-bytes)
                (throw (ex-info "Fiscal download exceeds the byte limit" {:reason :download-too-large})))
              {:url (str (.uri response))
               :content-type content-type
               :body (if (str/includes? content-type "text/")
                       (String. bytes StandardCharsets/UTF_8)
                       bytes)})))))))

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
